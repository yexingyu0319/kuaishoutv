// diag-cookie.mjs — 验证「先取 did cookie 再注入 Chrome」能否绕过首页风控
import { spawn } from 'node:child_process';
import { mkdirSync } from 'node:fs';

const PORT = 9335;
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const PROFILE = 'C:/kuaishoutv/.tmp/chrome-diag-cookie';
mkdirSync(PROFILE, { recursive: true });

// ① 服务端同款 did 引导（公开 H5 站点下发）
const UA_MOBILE = 'Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';
const boot = await fetch('https://m.kuaishou.com/', {
  headers: { 'User-Agent': UA_MOBILE }, redirect: 'follow', signal: AbortSignal.timeout(15000),
});
const pairs = new Map();
for (const raw of boot.headers.getSetCookie?.() ?? []) {
  const h = raw.split(';')[0]; const i = h.indexOf('=');
  if (i > 0) pairs.set(h.slice(0, i), h.slice(i + 1));
}
console.log(`did 引导：HTTP ${boot.status}  取到 cookie ${pairs.size} 个  did=${pairs.get('did') ?? '(无)'}`);

const chrome = spawn(CHROME, [
  '--headless=new', `--remote-debugging-port=${PORT}`, `--user-data-dir=${PROFILE}`,
  '--no-first-run', '--no-default-browser-check', '--window-size=1280,900', 'about:blank',
], { windowsHide: true, stdio: 'ignore' });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let ver = null;
const deadline = Date.now() + 20000;
while (Date.now() < deadline && !ver) {
  try { ver = await (await fetch(`http://127.0.0.1:${PORT}/json/version`, { signal: AbortSignal.timeout(1500) })).json(); } catch { await sleep(400); }
}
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

// ② 把 did/didv 注入到 kuaishou.com 域
for (const [name, value] of pairs) {
  await send('Network.setCookie', {
    name, value, domain: '.kuaishou.com', path: '/', secure: true, httpOnly: false, sameSite: 'None',
  });
}
const jar = await send('Network.getCookies', { urls: ['https://www.kuaishou.com/'] });
console.log(`注入后 cookie: ${(jar.result?.cookies ?? []).map((c) => c.name).join(', ') || '(空)'}`);

await send('Page.navigate', { url: 'https://www.kuaishou.com/new-reco' });
await sleep(9000);

const st = await send('Runtime.evaluate', {
  expression: `({ title: document.title, htmlLen: document.documentElement.innerHTML.length,
    slides: document.querySelectorAll('.swiper-slide').length,
    body: (document.body?.innerText || '').slice(0, 120) })`,
  returnByValue: true,
});
console.log('页面状态:', JSON.stringify(st.result?.result?.value));
const api = reqs.filter((r) => /\/rest\/|\/graphql/.test(r.url));
console.log(`API 请求 ${api.length} 个`);
for (const a of api.slice(-4)) console.log(`  ${a.status} ${a.url.slice(0, 88)}`);

ws.close(); chrome.kill();