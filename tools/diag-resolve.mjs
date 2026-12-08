// diag-resolve.mjs — 抽样诊断：为什么部分 photoId 解析失败
const UA_MOBILE = 'Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';
const UA_PC = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

const r0 = await fetch('https://m.kuaishou.com/', { headers: { 'User-Agent': UA_MOBILE }, signal: AbortSignal.timeout(15000) });
const pairs = new Map();
for (const raw of r0.headers.getSetCookie?.() ?? []) { const h = raw.split(';')[0]; const i = h.indexOf('='); if (i > 0) pairs.set(h.slice(0, i), h.slice(i + 1)); }
const cookie = `did=${pairs.get('did') ?? 'web_x'}; didv=${pairs.get('didv') ?? '1'}`;

const Q = `query visionHotRank($page: String) { visionHotRank(page: $page) { result items { name photoIds } } }`;
const gr = await fetch('https://www.kuaishou.com/graphql', {
  method: 'POST',
  headers: { 'User-Agent': UA_PC, Cookie: cookie, Referer: 'https://www.kuaishou.com/', Origin: 'https://www.kuaishou.com', 'Content-Type': 'application/json' },
  body: JSON.stringify({ operationName: 'visionHotRank', variables: { page: 'home' }, query: Q }),
  signal: AbortSignal.timeout(20000),
});
const items = (await gr.json()).data.visionHotRank.items;
const ids = items.flatMap((t) => t.photoIds.map((id) => ({ id, topic: t.name })));

function extractInitState(html) {
  const at = html.indexOf('window.INIT_STATE');
  if (at < 0) return null;
  const s = html.indexOf('{', at);
  let d = 0, str = false, esc = false;
  for (let i = s; i < html.length; i++) {
    const c = html[i];
    if (str) { if (esc) esc = false; else if (c === '\\') esc = true; else if (c === '"') str = false; }
    else if (c === '"') str = true;
    else if (c === '{') d++;
    else if (c === '}') { d--; if (!d) { try { return JSON.parse(html.slice(s, i + 1)); } catch { return null; } } }
  }
  return null;
}
function deepFind(node, depth = 0) {
  if (depth > 14 || !node || typeof node !== 'object') return null;
  if (!Array.isArray(node) && (node.mainMvUrls || node.manifest)) return node;
  for (const v of Object.values(node)) { const h = deepFind(v, depth + 1); if (h) return h; }
  return null;
}

// 取「最靠后」的一批 id（这些通常是长尾/冷门作品，最容易失败）
const sample = [...ids.slice(-14), ...ids.slice(0, 4)];
const reasons = new Map();
for (const { id, topic } of sample) {
  try {
    const r = await fetch(`https://v.m.chenzhongtech.com/fw/photo/${id}`, {
      headers: { 'User-Agent': UA_MOBILE, Cookie: cookie, Referer: 'https://v.m.chenzhongtech.com/', Accept: 'text/html,*/*' },
      signal: AbortSignal.timeout(20000),
    });
    if (!r.ok) { reasons.set(`SSR HTTP ${r.status}`, (reasons.get(`SSR HTTP ${r.status}`) ?? 0) + 1); console.log(`${id} [${topic.slice(0, 10)}] → HTTP ${r.status}`); continue; }
    const html = await r.text();
    const state = extractInitState(html);
    if (!state) { reasons.set('INIT_STATE 缺失', (reasons.get('INIT_STATE 缺失') ?? 0) + 1); console.log(`${id} → 无 INIT_STATE（HTML ${html.length}B）`); continue; }
    const photo = deepFind(state);
    if (!photo) { reasons.set('无作品对象', (reasons.get('无作品对象') ?? 0) + 1); console.log(`${id} → 有 INIT_STATE 但无 mainMvUrls/manifest`); continue; }
    const urls = (photo.mainMvUrls ?? []).map((x) => x?.url).filter((u) => typeof u === 'string');
    if (!urls.length) {
      const hasManifest = !!photo.manifest;
      reasons.set(hasManifest ? '仅 manifest（无 mainMvUrls）' : '无直链', (reasons.get(hasManifest ? '仅 manifest（无 mainMvUrls）' : '无直链') ?? 0) + 1);
      console.log(`${id} → mainMvUrls 空, manifest=${hasManifest}, keys=${Object.keys(photo).slice(0, 6).join(',')}`);
      continue;
    }
    const p = await fetch(urls[0], { headers: { Range: 'bytes=0-1' }, signal: AbortSignal.timeout(8000) });
    await p.arrayBuffer().catch(() => {});
    const key = `OK ${p.status}`;
    reasons.set(key, (reasons.get(key) ?? 0) + 1);
    console.log(`${id} → OK ${p.status} ${p.headers.get('content-type')}`);
  } catch (e) {
    const key = `异常 ${e.name}`;
    reasons.set(key, (reasons.get(key) ?? 0) + 1);
    console.log(`${id} → 异常 ${e.name}: ${e.message.slice(0, 60)}`);
  }
}
console.log('\n失败原因分布：');
for (const [k, v] of [...reasons].sort((a, b) => b[1] - a[1])) console.log(`  ${k}: ${v}`);