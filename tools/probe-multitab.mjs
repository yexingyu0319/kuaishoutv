// probe-multitab.mjs — 实测手机 Chrome「多标签并行」能否都拿到 feed（后台标签常被节流）
const PORT = 9222;
const SEEDS = [
  'https://www.kuaishou.com/new-reco',
  'https://www.kuaishou.com/?isHome=1',
];
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function newTab() {
  const r = await fetch(`http://127.0.0.1:${PORT}/json/new?about:blank`, { method: 'PUT' });
  return r.json();
}

async function connect(target) {
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((res, rej) => {
    ws.addEventListener('open', res, { once: true });
    ws.addEventListener('error', rej, { once: true });
  });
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
  return { ws, send, feeds };
}

const RX = /3x[a-z0-9]{10,}/g;
async function idsFrom(tab) {
  const out = new Set();
  for (const f of tab.feeds) {
    try {
      const b = await tab.send('Network.getResponseBody', { requestId: f.id });
      const text = b.result?.base64Encoded ? Buffer.from(b.result.body, 'base64').toString('utf8') : (b.result?.body ?? '');
      (text.match(RX) ?? []).forEach((x) => out.add(x));
    } catch { /* 已释放 */ }
  }
  return out;
}

// 现有前台标签 + 新建一个
const existing = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).filter((t) => t.type === 'page' && /kuaishou/.test(t.url));
const tabA = await connect(existing[0] ?? (await newTab()));
const tabB = await connect(await newTab());
await tabA.send('Emulation.setUserAgentOverride', { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36', platform: 'Win32' });
await tabB.send('Emulation.setUserAgentOverride', { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36', platform: 'Win32' });

console.log('两个标签同时导航（A 在前台，B 在后台）…');
await Promise.all([
  tabA.send('Page.navigate', { url: `${SEEDS[0]}?r=${Date.now()}` }),
  tabB.send('Page.navigate', { url: `${SEEDS[1]}&r=${Date.now()}` }),
]);
await sleep(12000);

const idsA = await idsFrom(tabA);
const idsB = await idsFrom(tabB);
console.log(`A（前台 ${SEEDS[0]}）: feed 请求 ${tabA.feeds.length} 个，photoId ${idsA.size} 个`);
console.log(`B（后台 ${SEEDS[1]}）: feed 请求 ${tabB.feeds.length} 个，photoId ${idsB.size} 个`);
console.log(`\n判定：${idsA.size && idsB.size ? '✅ 多标签并行可行' : idsA.size ? '⚠️ 只有前台标签拿到数据（后台被节流）' : '❌ 都不行'}`);

tabA.ws.close(); tabB.ws.close();
try { await fetch(`http://127.0.0.1:${PORT}/json/close/${tabB.targetId ?? ''}`); } catch {}