// capture-collect.mjs — 注入登录 cookie 后打开视频页，抓与收藏相关的真实请求
const PORT = 9222;
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
const COOKIE_FILE = 'C:/kuaishoutv/.tmp/ref-spider/KuaiShou-Spider-3ef36e335f87a31fe453bc6e0572435c0034902f/cookie.json';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const { readFileSync } = await import('node:fs');

const pages = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).filter((t) => t.type === 'page');
const page = pages.find((t) => /kuaishou/.test(t.url ?? '')) ?? pages[0];
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));

let seq = 0;
const pend = new Map();
const reqs = [];
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.requestWillBeSent') {
    const r = m.params.request;
    if (/collect|favorite|like/.test(r.url) || /collect|favorite/i.test(JSON.stringify(r.postData ?? ''))) {
      reqs.push({ method: r.method, url: r.url.slice(0, 150), postData: (r.postData ?? '').slice(0, 300) });
    }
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
await send('Emulation.setUserAgentOverride', { userAgent: PC_UA, platform: 'Win32', acceptLanguage: 'zh-CN,zh;q=0.9' });
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });

// 注入最新 cookie
const jar = JSON.parse(readFileSync(COOKIE_FILE, 'utf8')).cookie;
let n = 0;
for (const [name, value] of Object.entries(jar)) {
  await send('Network.setCookie', { name, value, domain: '.kuaishou.com', path: '/', secure: true, httpOnly: false, sameSite: 'None' }).catch(() => null);
  n++;
}
console.log(`注入 cookie ${n} 项`);

await send('Page.bringToFront', {}, 8000).catch(() => {});
// 打开一个作品详情页（已收藏的那条）
await send('Page.navigate', { url: 'https://www.kuaishou.com/short-video/3xyrup92wrkkykk' }, 30000).catch((e) => console.log('导航失败:', e.message));
await sleep(9000);

const st = await send('Runtime.evaluate', {
  expression: `(() => {
    const txt = (document.body?.innerText || '').replace(/\\s+/g, ' ');
    const btns = [...document.querySelectorAll('*')].filter(e => {
      const t = (e.textContent || '').trim();
      return /^(收藏|已收藏|取消收藏)$/.test(t) && e.childElementCount <= 3;
    }).map(e => ({ tag: e.tagName, cls: (e.className || '').toString().slice(0, 40), text: (e.textContent || '').trim() }));
    return { title: document.title, head: txt.slice(0, 100), collectBtns: btns.slice(0, 5),
             loggedIn: /userId=/.test(document.cookie || '') };
  })()`,
  returnByValue: true,
});
console.log('页面:', JSON.stringify(st.result?.result?.value, null, 1));

// 点收藏按钮（如果有）
const clicked = await send('Runtime.evaluate', {
  expression: `(() => {
    const el = [...document.querySelectorAll('*')].find(e => {
      const t = (e.textContent || '').trim();
      return /^(收藏|已收藏)$/.test(t) && e.childElementCount <= 3 && e.getBoundingClientRect().width > 0;
    });
    if (!el) return 'no-button';
    el.click();
    return 'clicked:' + (el.textContent || '').trim();
  })()`,
  returnByValue: true,
});
console.log('点击:', clicked.result?.result?.value);
await sleep(6000);

console.log(`\n捕获到 ${reqs.length} 条收藏相关请求：`);
for (const r of reqs.slice(-6)) {
  console.log(`  ${r.method} ${r.url}`);
  if (r.postData) console.log(`     body: ${r.postData}`);
}
ws.close();