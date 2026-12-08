// probe-scroll-load.mjs — 发现页(/ ?isHome=1)滚动能否触发分页加载，从而单轮拿到更多
const PORT = 9222;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const pages = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).filter((t) => t.type === 'page' && /kuaishou/.test(t.url));
if (!pages.length) { console.error('无快手标签'); process.exit(1); }
const ws = new WebSocket(pages[0].webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));

let seq = 0;
const pend = new Map();
const feeds = [];
const urls = new Map();
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') urls.set(m.params.requestId, m.params.response.url ?? '');
  if (m.method === 'Network.loadingFinished') {
    const u = urls.get(m.params.requestId) ?? '';
    if (/\/rest\/v\/(feed|photo)|\/graphql/.test(u)) feeds.push({ id: m.params.requestId, url: u });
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
await send('Emulation.setUserAgentOverride', {
  userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
  platform: 'Win32',
});

const before = feeds.length;
await send('Page.navigate', { url: `https://www.kuaishou.com/?isHome=1&r=${Date.now()}` });
await sleep(9000);
const afterLoad = feeds.length;
console.log(`首次加载：feed 请求 ${afterLoad - before} 个`);

// 滚动（两种方式都试：合成手势 + 页面内 scrollBy）
for (let i = 1; i <= 4; i++) {
  const b = feeds.length;
  try {
    await send('Input.synthesizeScrollGesture', {
      x: 640, y: 500, xDistance: 0, yDistance: -1600,
      speed: 2000, gestureSourceType: 'mouse', repeatCount: 0,
    }, 8000);
  } catch (e) { console.log(`  手势失败: ${e.message}`); }
  await send('Runtime.evaluate', { expression: 'window.scrollBy(0, window.innerHeight * 1.2)' }).catch(() => {});
  await sleep(3500);
  console.log(`  第 ${i} 次滚动 → 新增 feed 请求 ${feeds.length - b}（累计 ${feeds.length - before}）`);
}

const RX = /3x[a-z0-9]{10,}/g;
const ids = new Set();
for (const f of feeds.slice(before)) {
  try {
    const r = await send('Network.getResponseBody', { requestId: f.id });
    const text = r.result?.base64Encoded ? Buffer.from(r.result.body, 'base64').toString('utf8') : (r.result?.body ?? '');
    (text.match(RX) ?? []).forEach((x) => ids.add(x));
  } catch { /* 已释放 */ }
}
console.log(`\n总计：feed 请求 ${feeds.length - before} 个，photoId ${ids.size} 个`);
console.log(`判定：${feeds.length - before > afterLoad - before ? '✅ 滚动能触发分页' : '❌ 滚动不触发分页，只能靠重载换内容'}`);
ws.close();