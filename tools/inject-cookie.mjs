// inject-cookie.mjs — 把服务端登录 cookie 注入手机 Chrome，验证登录态在浏览器里是否生效
const PORT = 9222;
const DEV = process.argv[2] ?? '3A280DLJH000F4';
const COOKIE_FILE = 'C:/kuaishoutv/.tmp/ref-spider/KuaiShou-Spider-3ef36e335f87a31fe453bc6e0572435c0034902f/cookie.json';
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const { execFile } = await import('node:child_process');
const { promisify } = await import('node:util');
const { readFileSync } = await import('node:fs');
const run = promisify(execFile);
const ADB = 'C:\\Android\\platform-tools\\adb.exe';

const focus = async () => {
  const { stdout } = await run(ADB, ['-s', DEV, 'shell', 'dumpsys window | grep mCurrentFocus']).catch(() => ({ stdout: '' }));
  return /mCurrentFocus=Window\{[^}]*?\s(\S+\/\S+)\}/.exec(stdout ?? '')?.[1] ?? '';
};
if (!(await focus()).includes('com.android.chrome')) {
  await run(ADB, ['-s', DEV, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'https://www.kuaishou.com/new-reco']).catch(() => {});
  await sleep(6000);
}

const jar = JSON.parse(readFileSync(COOKIE_FILE, 'utf8')).cookie;
const pages = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).filter((t) => t.type === 'page');
const page = pages.find((t) => /kuaishou/.test(t.url ?? '')) ?? pages[0];
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));

let seq = 0;
const pend = new Map();
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); }
});
const send = (method, params = {}, timeoutMs = 25000) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    const t = setTimeout(() => { pend.delete(id); reject(new Error(`${method} 超时`)); }, timeoutMs);
    pend.set(id, (m) => { clearTimeout(t); resolve(m); });
  });
};

await send('Network.enable');
await send('Page.enable');
await send('Emulation.setUserAgentOverride', { userAgent: PC_UA, platform: 'Win32', acceptLanguage: 'zh-CN,zh;q=0.9' });
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });

// 注入全部 cookie 到 .kuaishou.com
let injected = 0;
for (const [name, value] of Object.entries(jar)) {
  const r = await send('Network.setCookie', {
    name, value, domain: '.kuaishou.com', path: '/', secure: true, httpOnly: false, sameSite: 'None',
  }).catch(() => null);
  if (r?.result?.success !== false) injected++;
}
console.log(`注入 cookie ${injected}/${Object.keys(jar).length} 项`);

await send('Page.bringToFront', {}, 8000).catch(() => {});
await send('Page.navigate', { url: `https://www.kuaishou.com/new-reco?r=${Date.now()}` }, 30000).catch((e) => console.log('导航失败:', e.message));
await sleep(10000);

const st = await send('Runtime.evaluate', {
  expression: `(() => {
    const txt = (document.body?.innerText || '').replace(/\\s+/g, ' ');
    return {
      title: document.title,
      hasLoginBtn: /^(登录|立即登录)$/.test('') ? false : [...document.querySelectorAll('*')].some(e => /^(登录|立即登录)$/.test((e.textContent||'').trim()) && e.childElementCount <= 2),
      bodyHead: txt.slice(0, 120),
      cookieLen: (document.cookie || '').length,
      hasUserId: /userId=/.test(document.cookie || ''),
    };
  })()`,
  returnByValue: true,
});
console.log('页面状态:', JSON.stringify(st.result?.result?.value, null, 1));

const jarNow = await send('Network.getCookies', { urls: ['https://www.kuaishou.com/'] });
const names = (jarNow.result?.cookies ?? []).map((c) => c.name);
console.log(`浏览器内 cookie：${names.length} 项，含 userId=${names.includes('userId')}，含 passToken=${names.includes('passToken')}`);
ws.close();