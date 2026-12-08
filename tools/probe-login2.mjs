// probe-login2.mjs — 手机 Chrome + 桌面 UA：能否进入快手桌面站并弹出登录二维码
const PORT = 9222;
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const pages = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).filter((t) => t.type === 'page');
const page = pages.find((t) => /kuaishou/.test(t.url ?? '')) ?? pages[0];
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));

let seq = 0;
const pend = new Map();
const api = [];
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const u = m.params.response?.url ?? '';
    if (/login|qr|scan|user\/profile|graphql/.test(u)) api.push({ u, s: m.params.response?.status });
  }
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
// 桌面 UA + 桌面视口：采集时这套组合能通过风控，登录页也应该能开
await send('Emulation.setUserAgentOverride', { userAgent: PC_UA, platform: 'Win32', acceptLanguage: 'zh-CN,zh;q=0.9' });
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });
await send('Page.bringToFront', {}, 8000).catch(() => {});

await send('Page.navigate', { url: 'https://www.kuaishou.com/' }, 30000).catch((e) => console.log('导航失败:', e.message));
await sleep(9000);

const st1 = await send('Runtime.evaluate', {
  expression: `(() => {
    const txt = (document.body?.innerText || '').replace(/\\s+/g, ' ');
    return { href: location.href, title: document.title, len: document.documentElement.innerHTML.length,
             bodyStart: txt.slice(0, 100),
             loginBtns: [...document.querySelectorAll('*')].filter(e => {
               const t = (e.textContent || '').trim();
               return /^(登录|立即登录|登录\\/注册)$/.test(t) && e.childElementCount <= 2;
             }).slice(0, 3).map(e => ({ tag: e.tagName, cls: (e.className || '').toString().slice(0, 30) })) };
  })()`,
  returnByValue: true,
});
console.log('首页状态:', JSON.stringify(st1.result?.result?.value));

// 点登录入口，等二维码
const clicked = await send('Runtime.evaluate', {
  expression: `(() => {
    const el = [...document.querySelectorAll('*')].find(e => {
      const t = (e.textContent || '').trim();
      return /^(登录|立即登录|登录\\/注册)$/.test(t) && e.childElementCount <= 2 && e.getBoundingClientRect().width > 0;
    });
    if (!el) return 'no-login-button';
    el.click();
    return 'clicked:' + el.tagName;
  })()`,
  returnByValue: true,
});
console.log('点击登录入口:', clicked.result?.result?.value);
await sleep(7000);

const st2 = await send('Runtime.evaluate', {
  expression: `(() => {
    const imgs = [...document.querySelectorAll('img,canvas')].map(e => {
      const r = e.getBoundingClientRect();
      return { tag: e.tagName, w: Math.round(r.width), h: Math.round(r.height), src: (e.src || '').slice(0, 60) };
    }).filter(x => x.w >= 100 && x.w <= 500 && x.h >= 100 && x.h <= 500);
    const txt = (document.body?.innerText || '').replace(/\\s+/g, ' ');
    return { href: location.href, qrCandidates: imgs, hasScanText: /扫码|二维码|手机快手|扫一扫/.test(txt),
             textSample: txt.slice(0, 200) };
  })()`,
  returnByValue: true,
});
const v = st2.result?.result?.value ?? {};
console.log('\n点击后:');
console.log('  href=' + v.href);
console.log('  含扫码字样=' + v.hasScanText);
console.log('  二维码尺寸候选=' + JSON.stringify((v.qrCandidates ?? []).slice(0, 4)));
console.log('  正文: ' + (v.textSample ?? '').slice(0, 160));

console.log('\n相关接口:');
for (const c of api.slice(-8)) console.log(`  ${c.s} ${c.u.slice(0, 86)}`);
ws.close();