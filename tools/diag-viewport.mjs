// diag-viewport.mjs — 确认当前页面的视口、可见性与活跃 target
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
console.log('所有 page target:');
const pages = list.filter((t) => t.type === 'page');
for (const p of pages) console.log(`  ${p.id} | ${(p.url || '').slice(0, 70)} | title=${(p.title || '').slice(0, 24)}`);

const page = pages.find((t) => /kuaishou/.test(t.url ?? '')) ?? pages[0];
console.log(`\n使用 target: ${page.id}`);

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

const r = await send('Runtime.evaluate', {
  expression: `({
    innerW: window.innerWidth, innerH: window.innerHeight,
    dpr: window.devicePixelRatio,
    scrollH: document.documentElement.scrollHeight,
    bodyH: document.body?.scrollHeight,
    visibility: document.visibilityState,
    href: location.href,
    ua: navigator.userAgent.slice(0, 60),
    videos: document.querySelectorAll('video').length,
    swiperSlides: document.querySelectorAll('.swiper-slide').length,
    nextBtns: document.querySelectorAll('.next-btn .next, .next').length,
    title: document.title,
  })`,
  returnByValue: true,
});
console.log('\n页面状态:', JSON.stringify(r.result?.result?.value, null, 1));
ws.close();