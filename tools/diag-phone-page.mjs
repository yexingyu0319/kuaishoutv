// diag-phone-page.mjs — 诊断手机 Chrome 上快手页面的真实结构
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const pages = list.filter((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
console.log(`快手 target 数: ${pages.length}`);
for (const p of pages) console.log(`  ${p.id} | ${p.url}`);

const page = pages[0];
if (!page) process.exit(1);
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pending = new Map();
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
});
const evaluate = (expression) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method: 'Runtime.evaluate', params: { expression, returnByValue: true, awaitPromise: true } }));
  return new Promise((r) => pending.set(id, r));
};

const probe = await evaluate(`(() => {
  const vids = [...document.querySelectorAll('video')];
  const imgs = [...document.querySelectorAll('img')].slice(0, 8).map(i => (i.src || '').slice(0, 110));
  const links = [...document.querySelectorAll('a[href]')].slice(0, 8).map(a => a.getAttribute('href'));
  return {
    href: location.href,
    title: document.title,
    readyState: document.readyState,
    videoCount: vids.length,
    videoSrcs: vids.slice(0, 3).map(v => (v.currentSrc || v.src || '').slice(0, 140)),
    imgSamples: imgs,
    linkSamples: links,
    bodyText: (document.body?.innerText || '').replace(/\\s+/g, ' ').slice(0, 300),
    hasInitState: !!window.INIT_STATE,
    winKeys: Object.keys(window).filter(k => /state|data|feed|video/i.test(k)).slice(0, 15),
  };
})()`);
console.log(JSON.stringify(probe.result?.result?.value, null, 1));
ws.close();