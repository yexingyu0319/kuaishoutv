// collect-phone-feed.mjs — 手机自动采集（桌面模式 + 反复重载），批量注入推荐源
// 用法： node collect-phone-feed.mjs [轮数=8] [设备=3A280DLJH000F4]
// 原理：手机 Chrome 用桌面 UA 打开快手 PC 推荐流，每轮导航都会触发一次 /rest/v/feed/hot
//       XHR，直接从响应体批量提取 photoId（每次约 40 条），比滑动 DOM 抓取可靠得多。
// 采集结束后自动把 UA/视口恢复成移动端，手机页面恢复可读。
const FEED = process.env.KSTV_FEED_URL ?? 'http://127.0.0.1:8787';
const ROUNDS = Number(process.argv[2] ?? 8);
const WAIT_MS = Number(process.env.KSTV_COLLECT_WAIT ?? 7000);
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

// 多入口轮换：单一入口采几轮就开始重复，实测轮换后每轮都是新内容。
// 搜索页（/search/video?searchKey=）实测拿不到 photoId（响应体取不到），先不纳入。
const SEEDS = [
  'https://www.kuaishou.com/new-reco?source=NewReco',   // 推荐流：每轮约 40 条
  'https://www.kuaishou.com/?isHome=1',                  // 发现页：每轮约 80 条
];

// 前置：把手机 Chrome 拉到前台。后台标签会被节流，导航会卡死；人为切换容易漏，脚本自己保证。
{
  const { execFile } = await import('node:child_process');
  const { promisify } = await import('node:util');
  const run = promisify(execFile);
  const ADB = 'C:\\Android\\platform-tools\\adb.exe';
  const DEV = process.argv[3] ?? '3A280DLJH000F4';
  const focus = async () => {
    const { stdout } = await run(ADB, ['-s', DEV, 'shell', 'dumpsys window | grep mCurrentFocus']).catch(() => ({ stdout: '' }));
    return /mCurrentFocus=Window\{[^}]*?\s(\S+\/\S+)\}/.exec(stdout ?? '')?.[1] ?? '';
  };
  let top = await focus();
  if (!top.includes('com.android.chrome')) {
    console.log(`手机前台是 ${top || '未知'}，正在把 Chrome 拉到前台…`);
    await run(ADB, ['-s', DEV, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d',
      'https://www.kuaishou.com/new-reco']).catch(() => {});
    await new Promise((r) => setTimeout(r, 5000));
    top = await focus();
    console.log(`切换后前台：${top || '未知'}`);
  }
}

const list = await (await fetch('http://127.0.0.1:9222/json')).json();
// 手机可能开了多个标签：优先选当前可见那个，否则 CDP 连上的是后台标签，
// navigate 会因为节流直接超时（实测报 "CDP Page.navigate 超时 25000ms"）。
const kPages = list.filter((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
const anyPage = list.filter((t) => t.type === 'page');
const page = kPages[0] ?? anyPage[0];
if (!page) { console.error('无可用页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const feedBodies = [];
const requestUrls = new Map();

ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  // 注意：必须在 loadingFinished 之后取 body，responseReceived 时体还没就绪
  if (m.method === 'Network.loadingFinished') {
    const url = requestUrls.get(m.params.requestId) ?? '';
    if (/\/rest\/v\/(feed|photo)|feed\/hot|\/graphql/.test(url)) feedBodies.push({ id: m.params.requestId, url });
  }
  if (m.method === 'Network.responseReceived') {
    requestUrls.set(m.params.requestId, m.params.response.url ?? '');
  }
});
const send = (method, params = {}, timeoutMs = 20000) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pend.delete(id);
      reject(new Error(`CDP ${method} 超时 ${timeoutMs}ms（页面可能已被切到后台并节流）`));
    }, timeoutMs);
    pend.set(id, (m) => { clearTimeout(timer); resolve(m); });
  });
};

const waitReady = async (maxMs) => {
  const deadline = Date.now() + maxMs;
  while (Date.now() < deadline) {
    try {
      const r = await send('Runtime.evaluate', { expression: 'document.readyState', returnByValue: true }, 5000);
      if (r.result?.result?.value === 'complete') return true;
    } catch { /* 导航中页面上下文会短暂不可用 */ }
    await new Promise((res) => setTimeout(res, 500));
  }
  return false;
};

await send('Network.enable');
await send('Page.enable');

// 把标签提到前台，避免后台节流导致导航/取体超时
await send('Page.bringToFront', {}, 8000).catch(() => {});

// 硬约束：后台标签会被 Chrome 节流，导航与取体都会卡死。前台不是可见状态就直接退出，
// 让调度器记一条明确原因，而不是挂着不动。
const vis = await send('Runtime.evaluate', { expression: 'document.visibilityState', returnByValue: true }, 8000).catch((e) => ({ error: e }));
const state = vis?.result?.result?.value;
if (state && state !== 'visible') {
  console.error(`Chrome 页面当前是 ${state}（后台标签被节流），请把手机 Chrome 切到前台再采集`);
  process.exit(2);
}
await send('Emulation.setUserAgentOverride', { userAgent: PC_UA, platform: 'Win32', acceptLanguage: 'zh-CN,zh;q=0.9' });
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });

const RX = /3x[a-z0-9]{10,}/g;
const all = new Set();

// 关键：快手 userId 也是 3x… 形态，全文正则会混入大量非作品 id。
// 优先按 JSON 字段精确取 photoId / photo_id；解析失败才退回正则。
function collectFromBody(text) {
  const out = new Set();
  try {
    const json = JSON.parse(text);
    const walk = (node, depth = 0) => {
      if (!node || typeof node !== 'object' || depth > 12) return;
      if (Array.isArray(node)) { for (const v of node) walk(v, depth + 1); return; }
      for (const [k, v] of Object.entries(node)) {
        if ((k === 'photoId' || k === 'photo_id') && typeof v === 'string' && /^3x[a-z0-9]{10,}$/.test(v)) out.add(v);
        else if (typeof v === 'object') walk(v, depth + 1);
      }
    };
    walk(json);
    if (out.size) return { ids: [...out], how: 'json' };
  } catch { /* 不是 JSON，退回正则 */ }
  return { ids: [...new Set(text.match(RX) ?? [])], how: 'regex' };
}

console.log(`手机采集开始：${ROUNDS} 轮重载（桌面模式）`);

for (let round = 1; round <= ROUNDS; round++) {
  const before = feedBodies.length;
  const seed = SEEDS[(round - 1) % SEEDS.length];
  const sep = seed.includes('?') ? '&' : '?';
  await send('Page.bringToFront', {}, 8000).catch(() => {});
  await send('Page.navigate', { url: `${seed}${sep}r=${Date.now()}` }, 30000);
  await waitReady(WAIT_MS);
  // feed 的 XHR 在页面 hydrate 之后才发，光等 readyState 会空手；等"真的有请求到达"
  const deadline = Date.now() + WAIT_MS + 10000;
  while (feedBodies.length === before && Date.now() < deadline) {
    await new Promise((r) => setTimeout(r, 400));
  }
  // 再给 loadingFinished 一点时间落地，否则 getResponseBody 取到空
  await new Promise((r) => setTimeout(r, 1200));

  let got = 0;
  const hows = [];
  for (const item of feedBodies.slice(before)) {
    try {
      const body = await send('Network.getResponseBody', { requestId: item.id });
      const text = body.result?.base64Encoded
        ? Buffer.from(body.result.body, 'base64').toString('utf8')
        : (body.result?.body ?? '');
      const { ids, how } = collectFromBody(text);
      hows.push(`${how}:${ids.length}`);
      for (const id of ids) { if (!all.has(id)) { all.add(id); got++; } }
    } catch { /* 响应体已释放，跳过 */ }
  }
  console.log(`  第 ${round} 轮：新增 ${got}，累计 ${all.size}${hows.length ? '  [' + hows.join(' ') + ']' : ''}  入口=${seed.split('?')[0]}`);
}

// 恢复移动端视口，手机上恢复正常显示
await send('Emulation.clearDeviceMetricsOverride').catch(() => {});
await send('Emulation.setUserAgentOverride', { userAgent: '' }).catch(() => {});
ws.close();

const ids = [...all];
console.log(`\n采集完成：${ids.length} 个唯一 photoId`);
if (!ids.length) process.exit(1);
const inj = await fetch(`${FEED}/inject`, {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ photoIds: ids }), signal: AbortSignal.timeout(180000),
});
console.log(`注入 → HTTP ${inj.status} ${await inj.text()}`);