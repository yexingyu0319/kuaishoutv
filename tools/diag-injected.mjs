// diag-injected.mjs — 诊断一批 photoId 的真实性：SSR 状态、是否图文、是否有直链
// 用法： node diag-injected.mjs <ids.json|逗号分隔>
import { readFileSync } from 'node:fs';

const arg = process.argv[2] ?? '';
let ids = [];
if (arg.endsWith('.json')) ids = JSON.parse(readFileSync(arg, 'utf8'));
else if (arg) ids = arg.split(',');
else if (process.env.IDS) ids = process.env.IDS.split(',');
if (!ids.length) { console.error('用法: node diag-injected.mjs <ids.json|id1,id2>'); process.exit(1); }

const UA_MOBILE = 'Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';

const r0 = await fetch('https://m.kuaishou.com/', { headers: { 'User-Agent': UA_MOBILE }, signal: AbortSignal.timeout(15000) });
const pairs = new Map();
for (const raw of r0.headers.getSetCookie?.() ?? []) {
  const h = raw.split(';')[0]; const i = h.indexOf('=');
  if (i > 0) pairs.set(h.slice(0, i), h.slice(i + 1));
}
const cookie = `did=${pairs.get('did') ?? 'web_x'}; didv=${pairs.get('didv') ?? '1'}`;

function state(html) {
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

const stats = new Map();
for (const id of ids.slice(0, 20)) {
  try {
    const r = await fetch(`https://v.m.chenzhongtech.com/fw/photo/${id}`, {
      headers: { 'User-Agent': UA_MOBILE, Cookie: cookie, Referer: 'https://v.m.chenzhongtech.com/', Accept: 'text/html,*/*' },
      signal: AbortSignal.timeout(15000),
    });
    if (!r.ok) { const k = `HTTP ${r.status}`; stats.set(k, (stats.get(k) ?? 0) + 1); console.log(`${id} → HTTP ${r.status}`); continue; }
    const html = await r.text();
    const st = state(html);
    if (!st) { stats.set('无 INIT_STATE', (stats.get('无 INIT_STATE') ?? 0) + 1); console.log(`${id} → 无 INIT_STATE（HTML ${html.length}B）`); continue; }
    const p = deepFind(st);
    if (!p) { stats.set('非作品页', (stats.get('非作品页') ?? 0) + 1); console.log(`${id} → 非作品页`); continue; }
    const manual = (p.mainMvUrls ?? []).map((x) => x?.url).filter((u) => typeof u === 'string');
    const kind = p.singlePicture ? '图文' : manual.length ? '视频' : '无直链';
    stats.set(kind, (stats.get(kind) ?? 0) + 1);
    console.log(`${id} → ${kind}  直链 ${manual.length} 条  「${(p.caption ?? '').slice(0, 20)}」`);
  } catch (e) {
    stats.set('异常', (stats.get('异常') ?? 0) + 1);
    console.log(`${id} → 异常 ${e.name}`);
  }
}
console.log('\n分布：');
for (const [k, v] of [...stats].sort((a, b) => b[1] - a[1])) console.log(`  ${k}: ${v}`);