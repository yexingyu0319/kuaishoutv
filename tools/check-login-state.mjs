// check-login-state.mjs — reload 后检查页面是否识别登录态
const PORT = 9222;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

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
const send = (method, params = {}, timeoutMs = 30000) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((resolve, reject) => {
    const t = setTimeout(() => { pend.delete(id); reject(new Error(`${method} 超时`)); }, timeoutMs);
    pend.set(id, (m) => { clearTimeout(t); resolve(m); });
  });
};

await send('Page.enable');
await send('Page.bringToFront', {}, 8000).catch(() => {});
await send('Page.reload', { ignoreCache: true }, 30000).catch((e) => console.log('reload 失败:', e.message));
await sleep(11000);

const st = await send('Runtime.evaluate', {
  expression: `(() => {
    const txt = (document.body?.innerText || '').replace(/\\s+/g, ' ');
    const loginBtns = [...document.querySelectorAll('*')].filter(e => {
      const t = (e.textContent || '').trim();
      return /^(登录|立即登录|登录\\/注册)$/.test(t) && e.childElementCount <= 2
        && e.getBoundingClientRect().width > 0;
    }).length;
    const avatarLike = [...document.querySelectorAll('img')].filter(i => {
      const r = i.getBoundingClientRect();
      return r.width >= 24 && r.width <= 60 && r.height === r.width;
    }).length;
    return { title: document.title, loginBtnCount: loginBtns, avatarLike,
             head: txt.slice(0, 90), cookieLen: (document.cookie||'').length };
  })()`,
  returnByValue: true,
});
console.log(JSON.stringify(st.result?.result?.value, null, 1));
ws.close();