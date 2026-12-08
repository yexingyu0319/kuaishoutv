// diag-pc-chrome.mjs — 诊断电脑端 Chrome（headless / headful）访问快手时的真实表现
// 用法： node diag-pc-chrome.mjs [headless|headful]
import { spawn } from 'node:child_process';
import { mkdirSync, rmSync } from 'node:fs';

const HEADLESS = (process.argv[2] ?? 'headless') === 'headless';
const PORT = 9334;
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const PROFILE = `C:/kuaishoutv/.tmp/chrome-diag-${HEADLESS ? 'hl' : 'hf'}`;
mkdirSync(PROFILE, { recursive: true });

const args = [
  `--remote-debugging-port=${PORT}`,
  `--user-data-dir=${PROFILE}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--window-size=1280,900',
  'about:blank',
];
if (HEADLESS) args.unshift('--headless=new');
const chrome = spawn(CHROME, args, { windowsHide: true, stdio: 'ignore' });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const deadline = Date.now() + 20000;
let ver = null;
while (Date.now() < deadline && !ver) {
  try { ver = await (await fetch(`http://127.0.0.1:${PORT}/json/version`, { signal: AbortSignal.timeout(1500) })).json(); } catch { await sleep(400); }
}
console.log(`模式=${HEADLESS ? 'headless' : 'headful'}  Chrome=${ver?.Browser ?? '未就绪'}`);

const created = await (await fetch(`http://127.0.0.1:${PORT}/json/new?about:blank`, { method: 'PUT' })).json();
const ws = new WebSocket(created.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const reqs = [];
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') reqs.push({ id: m.params.requestId, url: m.params.response.url ?? '', status: m.params.response.status });
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

await send('Network.enable');
await send('Page.enable');
await send('Page.navigate', { url: 'https://www.kuaishou.com/new-reco' });
await sleep(9000);

const st = await send('Runtime.evaluate', {
  expression: `({
    href: location.href, title: document.title, ready: document.readyState,
    htmlLen: document.documentElement.innerHTML.length,
    videos: document.querySelectorAll('video').length,
    slides: document.querySelectorAll('.swiper-slide').length,
    bodyText: (document.body?.innerText || '').slice(0, 160),
    webdriver: navigator.webdriver,
  })`,
  returnByValue: true,
});
console.log('页面状态:', JSON.stringify(st.result?.result?.value, null, 1));

const api = reqs.filter((r) => /\/rest\/|\/graphql|api/.test(r.url));
console.log(`网络请求共 ${reqs.length} 个，其中 API ${api.length} 个`);
for (const a of api.slice(-6)) console.log(`  ${a.status} ${a.url.slice(0, 90)}`);

ws.close();
chrome.kill();
try { rmSync(PROFILE, { recursive: true, force: true }); } catch {}