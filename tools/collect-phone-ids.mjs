// collect-phone-ids.mjs — 自动刷手机 Chrome 上的快手网页版，采集 photoId 并批量注入推荐源
// 用法： node collect-phone-ids.mjs [迭代次数=8] [设备序列号]
// 前置： adb forward tcp:9222 localabstract:chrome_devtools_remote ；手机 Chrome 打开 m.kuaishou.com
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const run = promisify(execFile);
const ITER = Number(process.argv[2] ?? 8);
const DEV = process.argv[3] ?? '3A280DLJH000F4';
const FEED = process.env.KSTV_FEED_URL ?? 'http://127.0.0.1:8787';
const ADB = 'C:\\Android\\platform-tools\\adb.exe';

const EXTRACT = `(() => {
  const out = new Set();
  const rx = /3x[a-z0-9]{8,}/g;
  const grab = (s) => { if (!s) return; const m = String(s).match(rx); if (m) m.forEach(x => out.add(x)); };
  for (const v of document.querySelectorAll('video')) { grab(v.src); grab(v.currentSrc); grab(v.getAttribute('poster')); }
  for (const a of document.querySelectorAll('a[href]')) grab(a.getAttribute('href'));
  for (const el of document.querySelectorAll('[data-photo-id],[data-id]')) { grab(el.getAttribute('data-photo-id')); grab(el.getAttribute('data-id')); }
  grab(location.href);
  return [...out];
})()`;

async function targets() {
  const r = await fetch('http://127.0.0.1:9222/json', { signal: AbortSignal.timeout(8000) });
  return r.json();
}

async function connect() {
  const list = await targets();
  const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
  if (!page) throw new Error('没有找到快手页面，先在手机 Chrome 打开 m.kuaishou.com');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => {
    ws.addEventListener('open', res, { once: true });
    ws.addEventListener('error', rej, { once: true });
  });
  let seq = 0;
  const pending = new Map();
  ws.addEventListener('message', (ev) => {
    let m; try { m = JSON.parse(ev.data); } catch { return; }
    if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
  });
  const send = (method, params) => {
    const id = ++seq;
    ws.send(JSON.stringify({ id, method, params }));
    return new Promise((res) => pending.set(id, res));
  };
  return { ws, send, url: page.url };
}

const collect = new Set();
const { ws, send } = await connect();
console.log(`已连接手机 Chrome：迭代 ${ITER} 次，每屏滑动一次`);

const { stdout: sizeOut } = await run(ADB, ['-s', DEV, 'shell', 'wm', 'size']);
const m = /(\d+)x(\d+)/.exec(sizeOut);
const [, W, H] = m ? m.map(Number) : [1080, 2400];
console.log(`屏幕 ${W}x${H}`);

for (let i = 1; i <= ITER; i++) {
  const r = await send('Runtime.evaluate', { expression: EXTRACT, returnByValue: true });
  const ids = r.result?.result?.value ?? [];
  const before = collect.size;
  ids.forEach((x) => collect.add(x));
  console.log(`  第 ${i} 屏: 本屏 ${ids.length} 个，新增 ${collect.size - before}，累计 ${collect.size}`);

  // 模拟上滑（保持手势自然：从下往上，带一点横向抖动）
  const x = Math.round(W * (0.42 + Math.random() * 0.16));
  await run(ADB, ['-s', DEV, 'shell', 'input', 'swipe',
    String(x), String(Math.round(H * 0.78)), String(x + 20), String(Math.round(H * 0.22)),
    String(220 + Math.floor(Math.random() * 120))]);
  await new Promise((r2) => setTimeout(r2, 2200 + Math.floor(Math.random() * 1200)));
}
ws.close();

const list = [...collect];
console.log(`\n采集完成：${list.length} 个唯一 photoId`);
if (!list.length) process.exit(1);

const inj = await fetch(`${FEED}/inject`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ photoIds: list }),
  signal: AbortSignal.timeout(20000),
});
console.log(`POST ${FEED}/inject → HTTP ${inj.status} ${await inj.text()}`);

const health = await (await fetch(`${FEED}/health`, { signal: AbortSignal.timeout(10000) })).json();
console.log(`注入后：pool=${health.rankIds} injected=${health.injected} cardsReady=${health.cardsReady}`);