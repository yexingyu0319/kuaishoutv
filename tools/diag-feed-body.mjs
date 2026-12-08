// diag-feed-body.mjs — 看 feed 响应体的真实格式，判断能否结构化提取 photoId
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
if (!page) { console.error('无快手页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const hits = [];
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const u = m.params.response.url ?? '';
    if (/\/rest\/v\/feed|\/feed\/hot/.test(u)) hits.push({ id: m.params.requestId, url: u, enc: m.params.response.headers?.['content-encoding'] ?? '-' });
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
const before = hits.length;
await send('Page.navigate', { url: `https://www.kuaishou.com/new-reco?source=NewReco&r=${Date.now()}` });
await new Promise((r) => setTimeout(r, 7000));

const fresh = hits.slice(before);
console.log(`新 feed 请求 ${fresh.length} 个`);
for (const h of fresh.slice(0, 2)) {
  console.log(`\nURL: ${h.url.slice(0, 90)}  content-encoding=${h.enc}`);
  try {
    const b = await send('Network.getResponseBody', { requestId: h.id });
    const raw = b.result?.base64Encoded ? Buffer.from(b.result.body, 'base64').toString('utf8') : (b.result?.body ?? '');
    console.log(`长度 ${raw.length}，base64=${!!b.result?.base64Encoded}`);
    console.log(`前 160 字符: ${JSON.stringify(raw.slice(0, 160))}`);
    console.log(`含 "photoId": ${raw.includes('"photoId"')}  含 "photo_id": ${raw.includes('"photo_id"')}`);
    const m = raw.match(/"photoId"\s*:\s*"([^"]+)"/);
    console.log(`首个 photoId 字段: ${m ? m[1] : '未找到'}`);
    const cnt = (raw.match(/"photoId"\s*:/g) || []).length;
    console.log(`"photoId" 字段出现次数: ${cnt}`);
    // 判断是否 JSONP
    console.log(`以 { 开头: ${raw.trimStart().startsWith('{')}  以 [ 开头: ${raw.trimStart().startsWith('[')}`);
  } catch (e) { console.log('取 body 失败:', e.message ?? e); }
}
ws.close();