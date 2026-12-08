// probe-reload.mjs — 验证「反复重载页面」能否每轮拿到新的一批 photoId
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
if (!page) { console.error('无快手页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const feedBodies = [];

ws.addEventListener('message', async (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const u = m.params.response.url ?? '';
    if (/\/rest\/v\/feed|\/feed\/hot|photo\/hot/.test(u)) {
      feedBodies.push({ id: m.params.requestId, url: u });
    }
  }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

await send('Network.enable');
await send('Page.enable');
// 关键：必须用桌面 UA + 桌面视口，PC 版推荐流才会走 /rest/v/feed/hot 的 XHR
await send('Emulation.setUserAgentOverride', {
  userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
  platform: 'Win32',
  acceptLanguage: 'zh-CN,zh;q=0.9',
});
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });

const RX = /3x[a-z0-9]{10,}/g;
const all = new Set();

for (let round = 1; round <= 3; round++) {
  const before = feedBodies.length;
  await send('Page.navigate', { url: `https://www.kuaishou.com/new-reco?source=NewReco&r=${Date.now()}` });
  await new Promise((r) => setTimeout(r, 7000));

  let got = 0;
  for (const item of feedBodies.slice(before)) {
    try {
      const body = await send('Network.getResponseBody', { requestId: item.id });
      const text = body.result?.base64Encoded
        ? Buffer.from(body.result.body, 'base64').toString('utf8')
        : (body.result?.body ?? '');
      const ids = [...new Set(text.match(RX) ?? [])];
      ids.forEach((x) => all.add(x));
      got += ids.length;
    } catch { /* 已释放 */ }
  }
  console.log(`第 ${round} 轮：新 feed 请求 ${feedBodies.length - before} 个，本轮抓到 ${got} 个 id，累计唯一 ${all.size}`);
}

console.log(`\n结论：重载 ${all.size > 15 ? '✅ 每轮都能拿到新内容' : '❌ 内容重复或拿不到'}`);
console.log('样例:', [...all].slice(0, 6).join(', '));
ws.close();