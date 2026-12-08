// probe-search.mjs — 验证快手 PC 搜索页能否作为第二采集入口（拿到新 photoId）
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
if (!page) { console.error('无快手页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const reqs = [];

ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const u = m.params.response.url ?? '';
    if (/kuaishou/.test(u) && !/\.(js|css|png|jpg|webp|svg|woff)/i.test(u)) reqs.push({ id: m.params.requestId, url: u });
  }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

await send('Network.enable');
await send('Page.enable');
await send('Emulation.setUserAgentOverride', {
  userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
  platform: 'Win32',
});
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });

const RX = /3x[a-z0-9]{10,}/g;
const seeds = [
  'https://www.kuaishou.com/search/video?searchKey=%E5%A4%A9%E6%B0%94',      // 天气
  'https://www.kuaishou.com/search/video?searchKey=%E7%BE%8E%E9%A3%9F',      // 美食
  'https://www.kuaishou.com/?isHome=1',                                       // 发现
];

for (const seed of seeds) {
  const before = reqs.length;
  await send('Page.navigate', { url: seed });
  await new Promise((r) => setTimeout(r, 7000));
  const fresh = reqs.slice(before);
  const apiReqs = fresh.filter((r) => /\/rest\/|\/graphql|api/.test(r.url));

  let ids = new Set();
  for (const item of apiReqs.slice(-6)) {
    try {
      const b = await send('Network.getResponseBody', { requestId: item.id });
      const text = b.result?.base64Encoded ? Buffer.from(b.result.body, 'base64').toString('utf8') : (b.result?.body ?? '');
      (text.match(RX) ?? []).forEach((x) => ids.add(x));
    } catch { /* 已释放 */ }
  }
  const domIds = await send('Runtime.evaluate', {
    expression: `[...new Set((document.documentElement.innerHTML.match(${RX}) || []))].slice(0,60)`,
    returnByValue: true,
  });
  (domIds.result?.result?.value ?? []).forEach((x) => ids.add(x));

  console.log(`${seed.slice(0, 60)}`);
  console.log(`   API 请求 ${apiReqs.length} 个 | 拿到 photoId ${ids.size} 个`);
  if (apiReqs.length) console.log(`   样例接口: ${apiReqs.slice(-2).map((r) => r.url.slice(0, 70)).join(' | ')}`);
  if (ids.size) console.log(`   样例 id: ${[...ids].slice(0, 4).join(', ')}`);
}
ws.close();