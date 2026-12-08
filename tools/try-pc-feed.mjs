// try-pc-feed.mjs — 在手机 Chrome 里用 PC UA 打开快手桌面版推荐流，检查能否拿到 photoId
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? '')) ?? list.find((t) => t.type === 'page');
if (!page) { console.error('没有可用的 page target'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pending = new Map();
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pending.set(id, r));
};

await send('Page.enable');
await send('Network.enable');
await send('Emulation.setUserAgentOverride', {
  userAgent: PC_UA,
  platform: 'Win32',
  acceptLanguage: 'zh-CN,zh;q=0.9',
});
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });

const nav = await send('Page.navigate', { url: 'https://www.kuaishou.com/new-reco' });
console.log('navigate:', JSON.stringify(nav.result ?? nav.error ?? {}));

for (let i = 1; i <= 8; i++) {
  await new Promise((r) => setTimeout(r, 2500));
  const r = await send('Runtime.evaluate', {
    expression: `(() => {
      const vids = [...document.querySelectorAll('video')];
      const fromVids = vids.flatMap(v => (v.currentSrc || v.src || '').match(/3x[a-z0-9]{8,}/g) || []);
      const fromHtml = (document.documentElement.innerHTML.match(/3x[a-z0-9]{12,}/g) || []);
      return { href: location.href, title: document.title, videoCount: vids.length,
               fromVids: [...new Set(fromVids)].slice(0, 5), htmlHits: fromHtml.length,
               htmlSample: [...new Set(fromHtml)].slice(0, 5) };
    })()`,
    returnByValue: true,
  });
  const v = r.result?.result?.value ?? {};
  console.log(`  [${i}] ${v.title || '-'} | video=${v.videoCount} | url 命中=${(v.fromVids || []).length} | html 命中=${v.htmlHits}`);
  console.log(`       href=${(v.href || '').slice(0, 80)}  ids=${JSON.stringify(v.fromVids ?? v.htmlSample ?? [])}`);
  if ((v.fromVids?.length || v.htmlHits)) break;
}
ws.close();