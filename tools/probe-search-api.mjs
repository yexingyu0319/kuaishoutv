// probe-search-api.mjs — 试试 PC 直连 graphql 的搜索接口能否批量拿 photoId（绕开被风控的页面）
const UA_MOBILE = 'Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';
const UA_PC = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

const boot = await fetch('https://m.kuaishou.com/', { headers: { 'User-Agent': UA_MOBILE }, signal: AbortSignal.timeout(15000) });
const pairs = new Map();
for (const raw of boot.headers.getSetCookie?.() ?? []) {
  const h = raw.split(';')[0]; const i = h.indexOf('=');
  if (i > 0) pairs.set(h.slice(0, i), h.slice(i + 1));
}
const cookie = `did=${pairs.get('did') ?? 'web_x'}; didv=${pairs.get('didv') ?? '1'}`;
console.log(`did 引导 HTTP ${boot.status}  did=${pairs.get('did') ?? '(无)'}`);

async function gql(operationName, query, variables) {
  const r = await fetch('https://www.kuaishou.com/graphql', {
    method: 'POST',
    headers: {
      'User-Agent': UA_PC, Cookie: cookie, Referer: 'https://www.kuaishou.com/',
      Origin: 'https://www.kuaishou.com', 'Content-Type': 'application/json; charset=utf-8', Accept: '*/*',
    },
    body: JSON.stringify({ operationName, variables, query }),
    signal: AbortSignal.timeout(20000),
  });
  const text = await r.text();
  if (!text.trim()) return { http: r.status, body: null, note: '空响应' };
  try { return { http: r.status, body: JSON.parse(text) }; } catch { return { http: r.status, body: null, note: text.slice(0, 120) }; }
}

function deepIds(node, key, out = new Set(), depth = 0) {
  if (!node || typeof node !== 'object' || depth > 12) return out;
  if (Array.isArray(node)) { for (const v of node) deepIds(v, key, out, depth + 1); return out; }
  for (const [k, v] of Object.entries(node)) {
    if (k === key && typeof v === 'string' && /^[0-9a-zA-Z]{8,}$/.test(v)) out.add(v);
    else if (typeof v === 'object') deepIds(v, key, out, depth + 1);
  }
  return out;
}

// ① 搜索作品
const searchQuery = `query visionSearchPhoto($keyword: String, $pcursor: String, $page: String) {
  visionSearchPhoto(keyword: $keyword, pcursor: $pcursor, page: $page) {
    result
    feeds { photo { id caption } }
    pcursor
  }
}`;
for (const kw of ['天气', '美食', '新闻']) {
  const r = await gql('visionSearchPhoto', searchQuery, { keyword: kw, pcursor: '', page: 'search' });
  const node = r.body?.data?.visionSearchPhoto;
  const ids = node ? deepIds(node, 'id') : new Set();
  console.log(`搜索「${kw}」→ HTTP ${r.http}  result=${node?.result ?? r.note}  feeds=${node?.feeds?.length ?? 0}  提取id=${ids.size}  样例=${[...ids].slice(0, 2).join(',')}`);
}

// ② 话题榜换 page 值（看是否有更多池子）
const rankQuery = `query visionHotRank($page: String) { visionHotRank(page: $page) { result items { name photoIds } } }`;
for (const page of ['home', 'hot', '1', '2']) {
  const r = await gql('visionHotRank', rankQuery, { page });
  const node = r.body?.data?.visionHotRank;
  const ids = (node?.items ?? []).flatMap((t) => t.photoIds ?? []);
  console.log(`热榜 page=${page} → result=${node?.result ?? r.note}  话题=${node?.items?.length ?? 0}  photoId=${ids.length}`);
}