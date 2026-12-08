// probe-public-source.mjs — 验证「公开热榜 → photoId → 新鲜直链」这条链此刻是否可用
// 无需登录、无需开放平台 app_id/access_token
const UA_MOBILE = 'Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';
const UA_PC = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

async function bootstrapCookie() {
  const r = await fetch('https://m.kuaishou.com/', {
    headers: { 'User-Agent': UA_MOBILE, Accept: 'text/html,application/xhtml+xml,*/*', 'Accept-Language': 'zh-CN,zh;q=0.9' },
    redirect: 'follow', signal: AbortSignal.timeout(15000),
  });
  const pairs = new Map();
  for (const raw of r.headers.getSetCookie?.() ?? []) {
    const head = raw.split(';')[0];
    const i = head.indexOf('=');
    if (i > 0) pairs.set(head.slice(0, i).trim(), head.slice(i + 1).trim());
  }
  return { did: pairs.get('did'), didv: pairs.get('didv'), status: r.status };
}

const Q = `query visionHotRank($page: String) { visionHotRank(page: $page) { result items { id name photoIds } } }`;

async function hotRank(cookie) {
  const r = await fetch('https://www.kuaishou.com/graphql', {
    method: 'POST',
    headers: {
      'User-Agent': UA_PC, Cookie: cookie, Referer: 'https://www.kuaishou.com/',
      Origin: 'https://www.kuaishou.com', 'Content-Type': 'application/json; charset=utf-8', Accept: '*/*',
    },
    body: JSON.stringify({ operationName: 'visionHotRank', variables: { page: 'home' }, query: Q }),
    signal: AbortSignal.timeout(20000),
  });
  const text = await r.text();
  if (!text.trim()) throw new Error(`empty body, HTTP ${r.status}`);
  return JSON.parse(text);
}

function extractInitState(html) {
  const at = html.indexOf('window.INIT_STATE');
  if (at < 0) return null;
  const start = html.indexOf('{', at);
  let depth = 0, inStr = false, esc = false;
  for (let i = start; i < html.length; i++) {
    const c = html[i];
    if (inStr) { if (esc) esc = false; else if (c === '\\') esc = true; else if (c === '"') inStr = false; }
    else { if (c === '"') inStr = true; else if (c === '{') depth++; else if (c === '}') { depth--; if (!depth) return JSON.parse(html.slice(start, i + 1)); } }
  }
  return null;
}

function deepFindPhoto(node, depth = 0) {
  if (depth > 14 || !node || typeof node !== 'object') return null;
  if (!Array.isArray(node) && (node.mainMvUrls || (node.manifest && node.coverUrls))) return node;
  for (const v of Object.values(node)) { const hit = deepFindPhoto(v, depth + 1); if (hit) return hit; }
  return null;
}

async function resolveStream(photoId, cookie) {
  const r = await fetch(`https://v.m.chenzhongtech.com/fw/photo/${photoId}`, {
    headers: { 'User-Agent': UA_MOBILE, Cookie: cookie, Referer: 'https://v.m.chenzhongtech.com/', Accept: 'text/html,application/xhtml+xml,*/*' },
    signal: AbortSignal.timeout(20000),
  });
  if (!r.ok) throw new Error(`SSR HTTP ${r.status}`);
  const photo = deepFindPhoto(extractInitState(await r.text()));
  if (!photo) throw new Error('INIT_STATE 中未找到作品对象');
  const urls = (photo.mainMvUrls ?? []).map((x) => x?.url).filter((u) => typeof u === 'string' && u.startsWith('https://'));
  return { urls, caption: photo.caption, durationMs: photo.duration, cover: photo.coverUrls?.[0]?.url };
}

const ck = await bootstrapCookie();
console.log(`① did 引导: HTTP ${ck.status}  did=${ck.did ?? '(none)'}`);
const cookie = `did=${ck.did ?? 'web_' + Math.random().toString(16).slice(2)}; didv=${ck.didv ?? Math.floor(Date.now() / 1000)}`;

const rank = await hotRank(cookie);
const node = rank?.data?.visionHotRank;
const ids = (node?.items ?? []).flatMap((t) => t.photoIds ?? []);
console.log(`② 热榜: result=${node?.result} 话题=${node?.items?.length} photoId=${ids.length}`);
console.log(`   首个话题: ${node?.items?.[0]?.name}`);

let ok = 0;
for (const id of ids.slice(0, 3)) {
  try {
    const s = await resolveStream(id, cookie);
    if (!s.urls.length) { console.log(`③ ${id}: 无 mainMvUrls`); continue; }
    const probe = await fetch(s.urls[0], { headers: { Range: 'bytes=0-1' }, signal: AbortSignal.timeout(12000) });
    console.log(`③ ${id}: 直链 ${s.urls.length} 条  HTTP ${probe.status}  ${probe.headers.get('content-type')}  ${probe.headers.get('content-range') ?? ''}  「${(s.caption ?? '').slice(0, 24)}」`);
    if (probe.status === 206 || probe.status === 200) ok++;
  } catch (e) {
    console.log(`③ ${id}: 失败 ${e.message}`);
  }
}
console.log(`\n结论: 热榜可用=${!!(node?.items?.length)}  直链可用=${ok}/3`);