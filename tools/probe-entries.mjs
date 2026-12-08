// probe-entries.mjs — 逐个探测候选采集入口，看哪个能拿到 photoId
const PORT = 9222;
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const CANDIDATES = [
  ['推荐流', 'https://www.kuaishou.com/new-reco'],
  ['发现页', 'https://www.kuaishou.com/?isHome=1'],
  ['精选', 'https://www.kuaishou.com/brilliant'],
  ['话题-天气', 'https://www.kuaishou.com/tag/%E5%A4%A9%E6%B0%94'],
  ['话题-美食', 'https://www.kuaishou.com/tag/%E7%BE%8E%E9%A3%9F'],
  ['直播列表', 'https://www.kuaishou.com/live'],
  ['短剧', 'https://www.kuaishou.com/short-drama'],
];

// 探测前先把手机 Chrome 拉到前台，否则整页导航会被节流（实测全部 navigate 超时）
{
  const { execFile } = await import('node:child_process');
  const { promisify } = await import('node:util');
  const run = promisify(execFile);
  const ADB = 'C:\\Android\\platform-tools\\adb.exe';
  const DEV = process.argv[2] ?? '3A280DLJH000F4';
  const focus = async () => {
    const { stdout } = await run(ADB, ['-s', DEV, 'shell', 'dumpsys window | grep mCurrentFocus']).catch(() => ({ stdout: '' }));
    return /mCurrentFocus=Window\{[^}]*?\s(\S+\/\S+)\}/.exec(stdout ?? '')?.[1] ?? '';
  };
  let top = await focus();
  if (!top.includes('com.android.chrome')) {
    console.log(`手机前台是 ${top || '未知'}，切到 Chrome…`);
    await run(ADB, ['-s', DEV, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'https://www.kuaishou.com/new-reco']).catch(() => {});
    await new Promise((r) => setTimeout(r, 6000));
    console.log(`切换后前台：${await focus()}`);
  }
}

const pages = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).filter((t) => t.type === 'page');
const page = pages.find((t) => /kuaishou/.test(t.url ?? '')) ?? pages[0];
if (!page) { console.error('无页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const hits = [];
const urls = new Map();

ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') urls.set(m.params.requestId, m.params.response.url ?? '');
  if (m.method === 'Network.loadingFinished') {
    const u = urls.get(m.params.requestId) ?? '';
    if (/\/rest\/v\/(feed|photo)|feed\/hot|\/graphql|search\/feed/.test(u)) hits.push({ id: m.params.requestId, url: u });
  }
});
const send = (method, params = {}, timeoutMs = 30000) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    const t = setTimeout(() => { pend.delete(id); reject(new Error(`${method} 超时`)); }, timeoutMs);
    pend.set(id, (m) => { clearTimeout(t); resolve(m); });
  });
};

await send('Network.enable');
await send('Page.enable');
await send('Emulation.setUserAgentOverride', { userAgent: PC_UA, platform: 'Win32' });
await send('Page.bringToFront', {}, 8000).catch(() => {});

const RX = /3x[a-z0-9]{10,}/g;

for (const [name, url] of CANDIDATES) {
  const before = hits.length;
  try {
    await send('Page.bringToFront', {}, 8000).catch(() => {});
    await send('Page.navigate', { url: `${url}${url.includes('?') ? '&' : '?'}r=${Date.now()}` }, 32000);
  } catch (e) {
    console.log(`${name.padEnd(10)} → 导航失败: ${e.message}`);
    continue;
  }
  const deadline = Date.now() + 14000;
  while (hits.length === before && Date.now() < deadline) await sleep(400);
  await sleep(1200);

  const ids = new Set();
  for (const h of hits.slice(before)) {
    try {
      const r = await send('Network.getResponseBody', { requestId: h.id });
      const text = r.result?.base64Encoded ? Buffer.from(r.result.body, 'base64').toString('utf8') : (r.result?.body ?? '');
      (text.match(RX) ?? []).forEach((x) => ids.add(x));
    } catch { /* 已释放 */ }
  }
  const domIds = await send('Runtime.evaluate', {
    expression: `[...new Set((document.documentElement.innerHTML.match(${RX}) || []))].length`,
    returnByValue: true,
  }).catch(() => ({ result: { result: { value: 0 } } }));
  console.log(`${name.padEnd(10)} → 接口请求 ${hits.length - before} 个 | photoId ${ids.size} 个 | DOM 另有 ${domIds.result?.result?.value ?? 0}`);
}
ws.close();