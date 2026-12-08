// diag-edge.mjs — 用 Edge 测快手首页是否仍被风控（临时 profile / 复制真实 profile）
// 用法： node diag-edge.mjs [tmp|copy] [headless|headful]
import { spawn, execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { mkdirSync, cpSync, existsSync, rmSync } from 'node:fs';

const run = promisify(execFile);
const MODE = process.argv[2] ?? 'tmp';
const HEADLESS = (process.argv[3] ?? 'headless') === 'headless';
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const REAL_PROFILE = `${process.env.LOCALAPPDATA}\\Microsoft\\Edge\\User Data`;
const WORK = `C:/kuaishoutv/.tmp/edge-diag-${MODE}-${HEADLESS ? 'hl' : 'hf'}`;
const PORT = 9336;

if (MODE === 'copy') {
  // 只复制身份相关的文件，避免拷几 GB 缓存；Edge 未运行才能复制
  mkdirSync(`${WORK}/Default`, { recursive: true });
  for (const f of ['Local State', 'Default/Cookies', 'Default/Network/Cookies', 'Default/Preferences', 'Default/Login Data']) {
    const src = `${REAL_PROFILE}/${f}`;
    if (existsSync(src)) {
      try { cpSync(src, `${WORK}/${f}`, { force: true }); console.log(`  已复制 ${f}`); } catch (e) { console.log(`  复制 ${f} 失败: ${e.message.slice(0, 60)}`); }
    }
  }
}

const args = [
  `--remote-debugging-port=${PORT}`,
  `--user-data-dir=${WORK}`,
  '--no-first-run', '--no-default-browser-check', '--window-size=1280,900',
  'about:blank',
];
if (HEADLESS) args.unshift('--headless=new');
const edge = spawn(EDGE, args, { windowsHide: true, stdio: 'ignore' });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let ver = null;
const deadline = Date.now() + 25000;
while (Date.now() < deadline && !ver) {
  try { ver = await (await fetch(`http://127.0.0.1:${PORT}/json/version`, { signal: AbortSignal.timeout(1500) })).json(); } catch { await sleep(500); }
}
if (!ver) { console.error('Edge DevTools 未就绪'); edge.kill(); process.exit(1); }
console.log(`Edge ${ver.Browser}  profile=${MODE}  ${HEADLESS ? 'headless' : 'headful'}`);

const created = await (await fetch(`http://127.0.0.1:${PORT}/json/new?about:blank`, { method: 'PUT' })).json();
const ws = new WebSocket(created.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0; const pend = new Map(); const reqs = [];
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') reqs.push({ url: m.params.response.url ?? '', status: m.params.response.status });
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

await send('Network.enable');
await send('Page.enable');

const jar = await send('Network.getCookies', { urls: ['https://www.kuaishou.com/'] });
const names = (jar.result?.cookies ?? []).map((c) => c.name);
console.log(`访问前已有 cookie: ${names.length ? names.slice(0, 8).join(', ') : '(空)'}${names.includes('did') ? '  ← 有 did' : ''}`);

await send('Page.navigate', { url: 'https://www.kuaishou.com/new-reco' });
await sleep(10000);

const st = await send('Runtime.evaluate', {
  expression: `({ title: document.title, htmlLen: document.documentElement.innerHTML.length,
    slides: document.querySelectorAll('.swiper-slide').length, videos: document.querySelectorAll('video').length,
    ua: navigator.userAgent.slice(0, 70), body: (document.body?.innerText || '').slice(0, 140) })`,
  returnByValue: true,
});
const v = st.result?.result?.value ?? {};
console.log('页面:', JSON.stringify({ title: v.title, htmlLen: v.htmlLen, slides: v.slides, videos: v.videos }));
console.log('UA:', v.ua);
console.log('正文片段:', JSON.stringify(v.body));
const api = reqs.filter((r) => /\/rest\/|\/graphql/.test(r.url));
console.log(`API 请求 ${api.length} 个${api.length ? '：' : ''}`);
for (const a of api.slice(-5)) console.log(`  ${a.status} ${a.url.slice(0, 88)}`);

const blocked = /"result":2/.test(v.body ?? '');
console.log(`\n判定：${blocked ? '❌ 仍被风控（result:2）' : api.length ? '✅ 通过，能拿到接口数据' : '⚠️ 未拦但也没请求，需进一步看'}`);

ws.close(); edge.kill();