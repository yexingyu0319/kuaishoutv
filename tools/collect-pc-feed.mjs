// collect-pc-feed.mjs — 手机 Chrome 打开快手 PC 推荐流，从 feed 响应体采集 photoId 并注入推荐源
// 用法： node collect-pc-feed.mjs [轮数=6] [设备=3A280DLJH000F4]
// 原理：不猜 DOM，直接监听 /aweme 或 xhr 响应体里的 photoId（一次响应通常 20 条）
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const run = promisify(execFile);
const ROUNDS = Number(process.argv[2] ?? 6);
const DEV = process.argv[3] ?? '3A280DLJH000F4';
const FEED = process.env.KSTV_FEED_URL ?? 'http://127.0.0.1:8787';
const ADB = 'C:\\Android\\platform-tools\\adb.exe';
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? '')) ?? list.find((t) => t.type === 'page');
if (!page) { console.error('无 page target'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pending = new Map();
const responseQueue = [];   // { requestId, url }

ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const { requestId, response, type } = m.params;
    // 只认 feed 类响应；comment/list 里混着评论作者 id，会把池子搞脏
    const url = response.url ?? '';
    if ((type === 'XHR' || type === 'Fetch') && /kuaishou|chenzhongtech/.test(url) &&
        !/comment|reply|user\/profile|live\/|collect/.test(url)) {
      responseQueue.push({ requestId, url, status: response.status });
    }
  }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pending.set(id, r));
};

await send('Network.enable');
await send('Page.enable');
await send('Emulation.setUserAgentOverride', { userAgent: PC_UA, platform: 'Win32', acceptLanguage: 'zh-CN,zh;q=0.9' });
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });
await send('Page.navigate', { url: 'https://www.kuaishou.com/new-reco' });

const collected = new Set();
const RX = /3x[a-z0-9]{10,}/g;

async function drainResponses(tag) {
  let added = 0;
  while (responseQueue.length) {
    const item = responseQueue.shift();
    try {
      const r = await send('Network.getResponseBody', { requestId: item.requestId });
      const body = r.result?.body ?? '';
      const text = r.result?.base64Encoded ? Buffer.from(body, 'base64').toString('utf8') : body;
      const ids = text.match(RX) ?? [];
      for (const id of ids) {
        if (!collected.has(id)) { collected.add(id); added++; }
      }
      if (ids.length) console.log(`    ← ${item.status} ${item.url.slice(0, 70)} … 命中 ${new Set(ids).size} 个 id`);
    } catch { /* 响应体可能已释放，忽略 */ }
  }
  if (added) console.log(`  ${tag}: 新增 ${added}，累计 ${collected.size}`);
  return added;
}

const { stdout: sizeOut } = await run(ADB, ['-s', DEV, 'shell', 'wm', 'size']);
const mm = /(\d+)x(\d+)/.exec(sizeOut);
const [, W, H] = mm ? mm.map(Number) : [1080, 2400];

console.log(`开始采集：${ROUNDS} 轮，每轮滑动一次`);
await new Promise((r) => setTimeout(r, 6000));
await drainResponses('初始');

for (let i = 1; i <= ROUNDS; i++) {
  const x = Math.round(W * (0.45 + Math.random() * 0.1));
  await run(ADB, ['-s', DEV, 'shell', 'input', 'swipe',
    String(x), String(Math.round(H * 0.75)), String(x + 15), String(Math.round(H * 0.25)),
    String(200 + Math.floor(Math.random() * 100))]);
  await new Promise((r) => setTimeout(r, 2600 + Math.floor(Math.random() * 1200)));
  const added = await drainResponses(`第 ${i} 轮`);
  // DOM 提取：每屏稳定给 3-5 个，实测有效率约 60%，作为主力来源
  const r = await send('Runtime.evaluate', {
    expression: `(() => {
      const rx = /3x[a-z0-9]{10,}/g; const out = new Set();
      for (const el of document.querySelectorAll('a[href]')) {
        const m = (el.getAttribute('href') || '').match(rx); if (m) m.forEach(x => out.add(x));
      }
      (document.documentElement.innerHTML.match(rx) || []).forEach(x => out.add(x));
      return [...out].slice(0, 40);
    })()`,
    returnByValue: true,
  });
  for (const id of r.result?.result?.value ?? []) collected.add(id);
  console.log(`  DOM：累计 ${collected.size}（本轮网络新增 ${added}）`);
}
ws.close();

const ids = [...collected];
console.log(`\n采集结束：${ids.length} 个唯一 photoId`);
if (!ids.length) process.exit(1);
const inj = await fetch(`${FEED}/inject`, {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ photoIds: ids }), signal: AbortSignal.timeout(20000),
});
console.log(`注入 → HTTP ${inj.status} ${await inj.text()}`);