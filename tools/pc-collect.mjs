// pc-collect.mjs — 电脑端无头 Chrome 采集（比手机快，无前台限制）
// 用法： node pc-collect.mjs [轮数=6] [端口=9333]
// 原理：启动 headless Chrome + CDP，逐个入口导航，抓 /rest/v/feed|graphql 响应体里的 photoId。
//       photoId 优先按 JSON 字段提取（快手 userId 也是 3x… 形态，全文正则会混入脏数据）。
import { spawn } from 'node:child_process';
import { mkdirSync, rmSync } from 'node:fs';

const ROUNDS = Number(process.argv[2] ?? 6);
const PORT = Number(process.argv[3] ?? 9333);
const FEED = process.env.KSTV_FEED_URL ?? 'http://127.0.0.1:8787';
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const PROFILE = 'C:/kuaishoutv/.tmp/chrome-collect-profile';

const SEEDS = [
  'https://www.kuaishou.com/new-reco?source=NewReco',
  'https://www.kuaishou.com/?isHome=1',
];

mkdirSync(PROFILE, { recursive: true });
const chrome = spawn(CHROME, [
  '--headless=new',
  `--remote-debugging-port=${PORT}`,
  `--user-data-dir=${PROFILE}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--disable-blink-features=AutomationControlled',
  '--window-size=1280,900',
  'about:blank',
], { windowsHide: true, stdio: 'ignore' });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function waitDevtools(timeoutMs = 20000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const r = await fetch(`http://127.0.0.1:${PORT}/json/version`, { signal: AbortSignal.timeout(2000) });
      if (r.ok) return await r.json();
    } catch { /* 还没起来 */ }
    await sleep(400);
  }
  throw new Error('Chrome DevTools 未在超时内就绪');
}

const version = await waitDevtools();
console.log(`Chrome ${version.Browser} 已就绪（port ${PORT}）`);

// 新建一个标签页
const created = await fetch(`http://127.0.0.1:${PORT}/json/new?about:blank`, { method: 'PUT' });
const target = await created.json();
const ws = new WebSocket(target.webSocketDebuggerUrl);
await new Promise((r, j) => {
  ws.addEventListener('open', r, { once: true });
  ws.addEventListener('error', j, { once: true });
});

let seq = 0;
const pend = new Map();
const feedBodies = [];
const reqUrls = new Map();

ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    reqUrls.set(m.params.requestId, m.params.response.url ?? '');
  }
  if (m.method === 'Network.loadingFinished') {
    const url = reqUrls.get(m.params.requestId) ?? '';
    if (/\/rest\/v\/(feed|photo)|feed\/hot|\/graphql/.test(url)) {
      feedBodies.push({ id: m.params.requestId, url });
    }
  }
});
const send = (method, params = {}, timeoutMs = 20000) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => { pend.delete(id); reject(new Error(`CDP ${method} 超时`)); }, timeoutMs);
    pend.set(id, (m) => { clearTimeout(timer); resolve(m); });
  });
};

await send('Network.enable');
await send('Page.enable');

const RX = /3x[a-z0-9]{10,}/g;
function extract(text) {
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
  } catch { /* 非 JSON，退回正则 */ }
  return { ids: [...new Set(text.match(RX) ?? [])], how: 'regex' };
}

const all = new Set();
console.log(`电脑端采集开始：${ROUNDS} 轮，入口轮换 ${SEEDS.length} 个`);

for (let round = 1; round <= ROUNDS; round++) {
  const seed = SEEDS[(round - 1) % SEEDS.length];
  const sep = seed.includes('?') ? '&' : '?';
  const before = feedBodies.length;

  await send('Page.navigate', { url: `${seed}${sep}r=${Date.now()}` }, 25000);
  // 等 feed 请求真正到达（比等 readyState 可靠）
  const deadline = Date.now() + 15000;
  while (feedBodies.length === before && Date.now() < deadline) await sleep(300);
  await sleep(1200);

  let got = 0;
  const hows = [];
  for (const item of feedBodies.slice(before)) {
    try {
      const b = await send('Network.getResponseBody', { requestId: item.id });
      const text = b.result?.base64Encoded ? Buffer.from(b.result.body, 'base64').toString('utf8') : (b.result?.body ?? '');
      const { ids, how } = extract(text);
      hows.push(`${how}:${ids.length}`);
      for (const id of ids) if (!all.has(id)) { all.add(id); got++; }
    } catch { /* 已释放 */ }
  }
  console.log(`  第 ${round} 轮：新增 ${got}，累计 ${all.size}${hows.length ? '  [' + hows.join(' ') + ']' : ''}  入口=${seed.split('?')[0]}`);
}

ws.close();
chrome.kill();
try { rmSync(PROFILE, { recursive: true, force: true }); } catch { /* 占用中，留着 */ }

const ids = [...all];
console.log(`\n采集完成：${ids.length} 个唯一 photoId`);
if (!ids.length) process.exit(1);
const inj = await fetch(`${FEED}/inject`, {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ photoIds: ids }), signal: AbortSignal.timeout(60000),
});
console.log(`注入 → HTTP ${inj.status} ${await inj.text()}`);