// feed-source.mjs — 快手TV 推荐源服务（公开链路，零授权依赖）
//
// 与 tools/authorized-catalog.mjs 的 /catalog.json 契约完全一致，App 端不用改：
//   { "live": [], "recommended": [ { id, title, coverUrl, streamUrls } ] }
//
// 与官方 OpenAPI 路线的区别：
//   - 不需要 app_id / access_token，不需要开放平台资质；
//   - 数据源 = www.kuaishou.com/graphql 的公开热榜 + v.m.chenzhongtech.com 的公开作品页 SSR；
//   - **目录里存的是 photoId，直链在返回前现解析**——这是直链不会过期的关键。
//
// 用法：
//   node tools/feed-source.mjs
//   环境变量：KSTV_FEED_PORT(默认 8787) KSTV_FEED_CARDS(默认 30) KSTV_RANK_TTL_MS(默认 600000)
import { createServer } from 'node:http';
import { readFileSync, writeFileSync, mkdirSync, existsSync, statSync } from 'node:fs';
import { spawn } from 'node:child_process';
import { dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

// ---------- 访问口令：保护登录态与采集入库接口（可选强制） ----------
// 登录 cookie 是敏感凭证，/login/*、/collect、/inject 不该被局域网内任何设备随手调用。
// 默认不强制（KSTV_REQUIRE_TOKEN=1 才生效），避免打断已上线的 App。
const TOKEN_FILE = process.env.KSTV_TOKEN_FILE ?? 'C:/kuaishoutv/.state/kstv-token.txt';
const REQUIRE_TOKEN = process.env.KSTV_REQUIRE_TOKEN === '1';
let accessToken = '';

function loadOrCreateToken() {
  try {
    if (existsSync(TOKEN_FILE)) {
      accessToken = readFileSync(TOKEN_FILE, 'utf8').trim();
      if (accessToken) return accessToken;
    }
    accessToken = Array.from({ length: 32 }, () => 'abcdefghijkmnpqrstuvwxyz23456789'[Math.floor(Math.random() * 32)]).join('');
    mkdirSync(dirname(TOKEN_FILE), { recursive: true });
    writeFileSync(TOKEN_FILE, accessToken, 'utf8');
    console.log(`已生成访问口令：${TOKEN_FILE}`);
  } catch (e) {
    console.error(`口令文件不可用（将不强制）：${e.message}`);
  }
  return accessToken;
}

function tokenOk(req, url) {
  if (!REQUIRE_TOKEN) return true;
  const given = req.headers['x-kstv-token'] || url.searchParams.get('token') || '';
  return given && given === accessToken;
}

// ---------- 账号登录（Python sidecar：KuaiShou-Spider 的纯算法签名实现） ----------
const PYTHON = 'C:/Users/yexingyu/AppData/Local/Programs/Python/Python312/python.exe';
const NODE_BIN = 'C:/Users/yexingyu/AppData/Local/Programs/DeepSeek Harness/resources/runtime/primary-runtime/dependencies/node/bin';
const KS_REPO = 'C:/kuaishoutv/.tmp/ref-spider/KuaiShou-Spider-3ef36e335f87a31fe453bc6e0572435c0034902f';
const QR_PNG = `${KS_REPO}/qr_live.png`;
const KS_COOKIE = `${KS_REPO}/cookie.json`;
const KS_LOG = 'C:/kuaishoutv/.tmp/qr-loop.log';
let loginProc = null;      // 当前登录循环进程
let loginStartedAt = 0;

function pythonEnv() {
  return { ...process.env, PYTHONIOENCODING: 'utf-8', PATH: `${NODE_BIN};${process.env.PATH ?? ''}` };
}

function loginState() {
  let loggedIn = false;
  let userId = '';
  let savedAt = '';
  try {
    if (existsSync(KS_COOKIE)) {
      const raw = JSON.parse(readFileSync(KS_COOKIE, 'utf8'));
      const jar = raw.cookie ?? {};
      loggedIn = Object.keys(jar).length > 0 && !!(jar.passToken || jar['kuaishou.server.webday7_st']);
      userId = String(jar.userId ?? '');
      savedAt = String(raw.savedAt ?? '');
    }
  } catch { /* ignore */ }
  let round = 0;
  let remainSec = -1;
  try {
    if (existsSync(KS_LOG)) {
      round = (readFileSync(KS_LOG, 'utf8').match(/第 \d+ 轮/g) ?? []).length;
    }
    if (existsSync(QR_PNG)) remainSec = Math.max(0, Math.round(55 - (Date.now() - statSyncSafe(QR_PNG)) / 1000));
  } catch { /* ignore */ }
  return { loggedIn, userId, savedAt, round, remainSec, running: !!loginProc && loginProc.exitCode === null };
}

function statSyncSafe(p) {
  try { return statSync(p).mtimeMs; } catch { return Date.now(); }
}
// 只存"采集来源的 id + 已解析卡片的元数据"，直链仍由 fresh() 按 TTL 过滤，过期自动重解析。
const STATE_FILE = process.env.KSTV_STATE_FILE
  ?? joinPath(dirname(fileURLToPath(import.meta.url)), '..', '.state', 'feed-state.json');

function joinPath(...parts) {
  return parts.join('/').replace(/\/+/g, '/');
}

const UA_MOBILE = 'Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';
const UA_PC = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

const PORT = Number(process.env.KSTV_FEED_PORT ?? 8787);
// 只本机可访问用 127.0.0.1；要让电视盒子走局域网直连，设 KSTV_FEED_HOST=0.0.0.0
const HOST = process.env.KSTV_FEED_HOST ?? '127.0.0.1';
const TARGET_CARDS = Number(process.env.KSTV_FEED_CARDS ?? 30);
const RANK_TTL_MS = Number(process.env.KSTV_RANK_TTL_MS ?? 10 * 60 * 1000);   // 热榜集合刷新
const STREAM_TTL_MS = Number(process.env.KSTV_STREAM_TTL_MS ?? 8 * 60 * 1000); // 直链有效期（KsApi 同一口径）
const RESOLVE_CONCURRENCY = Number(process.env.KSTV_RESOLVE_CONCURRENCY ?? 6);
// 解析池上限：热榜一次能给七百多条，池越大可轮换的批次越多（"无限刷新"的底气）。
// 默认 400 条 ≈ 13 屏；不是所有条目都能解析成功（图文/失效），实际可用数略少。
const POOL_LIMIT = Number(process.env.KSTV_FEED_POOL ?? 400);
// 注入项上限：超出后按"最久未被目录取用"淘汰（LRU），避免手机采集把池子撑爆
const MAX_EXTRA = Number(process.env.KSTV_MAX_EXTRA ?? 2000);

/** 按 LRU 淘汰多余注入项：去掉最久没被目录取用的，同时从 rankIds 里摘掉 */
function pruneExtras() {
  if (state.extraIds.length <= MAX_EXTRA) return 0;
  const drop = state.extraIds
    .map((id) => [id, state.extraLastUsed.get(id) ?? 0])
    .sort((a, b) => a[1] - b[1])
    .slice(0, state.extraIds.length - MAX_EXTRA)
    .map(([id]) => id);
  const dropSet = new Set(drop);
  state.extraIds = state.extraIds.filter((id) => !dropSet.has(id));
  state.rankIds = state.rankIds.filter((id) => !dropSet.has(id));
  for (const id of drop) {
    state.extraLastUsed.delete(id);
    state.cooldown.delete(id);
  }
  state.stats.evicted += drop.length;
  return drop.length;
}

const state = {
  cookie: null, cookieAt: 0,
  rankIds: [], rankAt: 0, topics: 0,
  cards: new Map(),      // photoId -> { title, coverUrl, durationMs, urls[], at }
  resolving: new Set(),
  skip: new Set(),       // 图文作品：永久跳过，不再占并发
  cooldown: new Map(),   // 临时失败：photoId -> { count, until }
  extraIds: [],          // 外部注入（手机自动刷采集到的 photoId），优先级高于热榜
  extraLastUsed: new Map(),  // photoId -> 最近一次被目录取用的时间（LRU 淘汰依据）
  cursor: 0,             // 目录轮换游标：每次请求换一批，刷新才有意义
  telemetry: { events: [], counters: {} },   // App 上报（起播/解析/目录加载结果）
  favorites: new Map(),   // photoId -> { title, addedAt, devices[] }：盒子和手机共用一份收藏
  personalized: { ids: [], at: 0, userId: '', titles: {} },
  lastCollectAt: 0,   // 上次拉快手真实收藏的时间   // 登录态个性化推荐（合入目录最前）
  stats: { rankRefresh: 0, resolved: 0, skipped: 0, failed: 0, served: 0, injected: 0, rotated: 0, evicted: 0 },
};

// ---------- 状态读写 ----------
function loadState() {
  try {
    if (!existsSync(STATE_FILE)) return;
    const raw = JSON.parse(readFileSync(STATE_FILE, 'utf8'));
    state.extraIds = Array.isArray(raw.extraIds) ? raw.extraIds.filter((x) => typeof x === 'string') : [];
    const lu = raw.extraLastUsed && typeof raw.extraLastUsed === 'object' ? raw.extraLastUsed : {};
    state.extraLastUsed = new Map(Object.entries(lu).filter(([k, v]) => typeof k === 'string' && Number.isFinite(Number(v))).map(([k, v]) => [k, Number(v)]));
    state.cursor = Number(raw.cursor) || 0;
    if (raw.telemetry && typeof raw.telemetry === 'object') {
      state.telemetry.counters = raw.telemetry.counters ?? {};
      state.telemetry.events = Array.isArray(raw.telemetry.events) ? raw.telemetry.events.slice(-200) : [];
    }
    if (Array.isArray(raw.favorites)) {
      for (const f of raw.favorites) {
        if (f && typeof f.photoId === 'string') {
          state.favorites.set(f.photoId, {
            title: typeof f.title === 'string' ? f.title : '',
            addedAt: Number(f.addedAt) || Date.now(),
            devices: Array.isArray(f.devices) ? f.devices.filter((d) => typeof d === 'string') : [],
          });
        }
      }
    }
    state.stats.injected = Number(raw.stats?.injected) || state.extraIds.length;
    state.stats.resolved = Number(raw.stats?.resolved) || 0;
    state.stats.skipped = Number(raw.stats?.skipped) || 0;
    state.stats.failed = Number(raw.stats?.failed) || 0;
    for (const [id, card] of Object.entries(raw.cards ?? {})) {
      if (card && Array.isArray(card.urls) && card.urls.length) state.cards.set(id, card);
    }
    for (const id of raw.skip ?? []) state.skip.add(id);
    console.log(`已恢复状态：注入 ${state.extraIds.length} 条 / 卡片 ${state.cards.size} 张 / 跳过 ${state.skip.size} 条`);
  } catch (e) {
    console.error(`状态恢复失败（忽略并重建）：${e.message}`);
  }
}

let saveTimer = null;
function saveState() {
  if (saveTimer) return;
  saveTimer = setTimeout(() => {
    saveTimer = null;
    try {
      mkdirSync(dirname(STATE_FILE), { recursive: true });
      const cards = {};
      const now = Date.now();
      for (const [id, card] of state.cards) {
        if (now - card.at < 6 * 60 * 60 * 1000) cards[id] = card;   // 只存 6 小时内的
      }
      writeFileSync(STATE_FILE, JSON.stringify({
        savedAt: new Date().toISOString(),
        extraIds: state.extraIds.slice(0, MAX_EXTRA),
        extraLastUsed: Object.fromEntries(
          state.extraIds.slice(0, MAX_EXTRA)
            .map((id) => [id, state.extraLastUsed.get(id) ?? 0])
            .filter(([, t]) => t > 0)
        ),
        cursor: state.cursor,
        cards,
        skip: [...state.skip].slice(0, 2000),
        stats: state.stats,
        telemetry: { counters: state.telemetry.counters, events: state.telemetry.events.slice(-200) },
        favorites: [...state.favorites.entries()].map(([photoId, f]) => ({ photoId, ...f })),
      }), 'utf8');
    } catch (e) {
      console.error(`状态保存失败：${e.message}`);
    }
  }, 5000);
}

// ---------- ① did 引导（公开 H5 站点下发，无需登录） ----------
async function cookie() {
  if (state.cookie && Date.now() - state.cookieAt < 30 * 60 * 1000) return state.cookie;
  try {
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
    const did = pairs.get('did') ?? `web_${Math.random().toString(16).slice(2)}`;
    const didv = pairs.get('didv') ?? String(Math.floor(Date.now() / 1000));
    state.cookie = `did=${did}; didv=${didv}`;
    state.cookieAt = Date.now();
  } catch {
    state.cookie = `did=web_${Math.random().toString(16).slice(2)}; didv=${Math.floor(Date.now() / 1000)}`;
    state.cookieAt = Date.now();
  }
  return state.cookie;
}

// ---------- ② 公开热榜：49 个话题 / 数百 photoId ----------
const RANK_QUERY = `query visionHotRank($page: String) { visionHotRank(page: $page) { result items { id name photoIds } } }`;

async function refreshRank() {
  const ck = await cookie();
  const r = await fetch('https://www.kuaishou.com/graphql', {
    method: 'POST',
    headers: {
      'User-Agent': UA_PC, Cookie: ck, Referer: 'https://www.kuaishou.com/',
      Origin: 'https://www.kuaishou.com', 'Content-Type': 'application/json; charset=utf-8', Accept: '*/*',
    },
    body: JSON.stringify({ operationName: 'visionHotRank', variables: { page: 'home' }, query: RANK_QUERY }),
    signal: AbortSignal.timeout(20000),
  });
  const text = await r.text();
  if (!text.trim()) throw new Error(`热榜空响应 HTTP ${r.status}`);
  const json = JSON.parse(text);
  const node = json?.data?.visionHotRank;
  if (node?.result !== 1) throw new Error(`热榜 result=${node?.result}（风控命中则换 did 重试）`);

  // 逐话题轮转取样，避免前几名话题占满目录
  const topics = (node.items ?? []).filter((t) => (t.photoIds ?? []).length);
  const ids = [];
  const longest = Math.max(0, ...topics.map((t) => t.photoIds.length));
  for (let pos = 0; pos < longest; pos++) {
    for (const t of topics) if (t.photoIds.length > pos) ids.push(t.photoIds[pos]);
  }
  // 注入的（手机采集）排在热榜前面；登录态的个性化推荐排最前面
  const pers = state.personalized.ids.filter((id) => !ids.includes(id));
  state.rankIds = [...new Set([...pers, ...state.extraIds, ...ids])];
  state.topics = topics.length;
  state.rankAt = Date.now();
  state.stats.rankRefresh++;
  return state.rankIds.length;
}

// ---------- ③ 公开作品页 SSR → 新鲜直链 ----------
function extractInitState(html) {
  const at = html.indexOf('window.INIT_STATE');
  if (at < 0) return null;
  const start = html.indexOf('{', at);
  if (start < 0) return null;
  let depth = 0, inStr = false, esc = false;
  for (let i = start; i < html.length; i++) {
    const ch = html[i];
    if (inStr) {
      if (esc) esc = false;
      else if (ch === '\\') esc = true;
      else if (ch === '"') inStr = false;
    } else if (ch === '"') inStr = true;
    else if (ch === '{') depth++;
    else if (ch === '}') { depth--; if (depth === 0) { try { return JSON.parse(html.slice(start, i + 1)); } catch { return null; } } }
  }
  return null;
}

function deepFindPhoto(node, depth = 0) {
  if (depth > 14 || !node || typeof node !== 'object') return null;
  if (!Array.isArray(node) && (node.mainMvUrls || (node.manifest && node.coverUrls))) return node;
  for (const v of Object.values(node)) { const hit = deepFindPhoto(v, depth + 1); if (hit) return hit; }
  return null;
}

async function resolvePhoto(photoId) {
  const ck = await cookie();
  const r = await fetch(`https://v.m.chenzhongtech.com/fw/photo/${photoId}`, {
    headers: {
      'User-Agent': UA_MOBILE, Cookie: ck, Referer: 'https://v.m.chenzhongtech.com/',
      Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8', 'Accept-Language': 'zh-CN,zh;q=0.9',
    },
    signal: AbortSignal.timeout(20000),
  });
  if (!r.ok) throw new Error(`SSR HTTP ${r.status}`);
  const photo = deepFindPhoto(extractInitState(await r.text()));
  if (!photo) throw new Error('INIT_STATE 中未找到作品对象');

  const urls = (photo.mainMvUrls ?? [])
    .map((x) => x?.url)
    .filter((u) => typeof u === 'string' && u.startsWith('https://'));
  if (!urls.length) {
    // 图文作品（singlePicture）本来就没有视频直链——这是正常情况，不是失败
    const err = new Error(photo.singlePicture ? '图文作品（无视频直链）' : '无 mainMvUrls');
    err.nonVideo = !!photo.singlePicture;
    throw err;
  }

  return {
    title: (typeof photo.caption === 'string' && photo.caption.trim()) ? photo.caption.trim() : '快手视频',
    coverUrl: photo.coverUrls?.[0]?.url ?? undefined,
    durationMs: Number(photo.duration) || undefined,
    urls: [...new Set(urls)].slice(0, 3),
  };
}

// 直链有效性抽检（Range 0-1，避免把过期地址发给电视）
async function urlAlive(url) {
  try {
    const r = await fetch(url, { headers: { Range: 'bytes=0-1' }, signal: AbortSignal.timeout(6000), redirect: 'follow' });
    await r.arrayBuffer().catch(() => {});
    return r.status === 206 || r.status === 200;
  } catch { return false; }
}

function fresh(photoId) {
  const card = state.cards.get(photoId);
  return card && Date.now() - card.at < STREAM_TTL_MS ? card : null;
}

// ---------- ④ 后台滚动补卡（并发受限；图文跳过、临时失败退避） ----------
function candidate() {
  const now = Date.now();
  return state.rankIds.slice(0, POOL_LIMIT).find((id) => {
    if (fresh(id) || state.resolving.has(id) || state.skip.has(id)) return false;
    const cd = state.cooldown.get(id);
    return !cd || now >= cd.until;
  });
}

async function pump() {
  while (state.resolving.size < RESOLVE_CONCURRENCY) {
    const next = candidate();
    if (!next) return;
    state.resolving.add(next);
    resolvePhoto(next)
      .then(async (card) => {
        if (!(await urlAlive(card.urls[0]))) throw new Error('直链抽检未通过');
        state.cards.set(next, { ...card, at: Date.now() });
        state.cooldown.delete(next);
        state.stats.resolved++;
        saveState();
      })
      .catch((e) => {
        if (e?.nonVideo) { state.skip.add(next); state.stats.skipped++; saveState(); return; }
        saveState();
        // 临时失败：失败越多冷却越久（60s → 5min → 30min）
        const prev = state.cooldown.get(next)?.count ?? 0;
        const count = prev + 1;
        const wait = [60_000, 300_000, 1_800_000][Math.min(count - 1, 2)];
        state.cooldown.set(next, { count, until: Date.now() + wait });
        state.stats.failed++;
      })
      .finally(() => { state.resolving.delete(next); pump(); });
  }
}

const toCard = (id) => {
  const card = state.cards.get(id);
  return { id: `ks-${id}`, title: card.title, coverUrl: card.coverUrl, streamUrls: card.urls, durationMs: card.durationMs };
};

/** rotate=true 时按游标轮换取样：每刷新一次换一批，内容不会永远固定。 */
function readyCards(limit, rotate = false) {
  const pool = state.rankIds.slice(0, POOL_LIMIT).filter((id) => fresh(id));
  if (!pool.length) return [];
  if (!rotate) return pool.slice(0, limit).map(toCard);

  const start = state.cursor % pool.length;
  const out = [];
  for (let i = 0; i < pool.length && out.length < limit; i++) {
    const pid = pool[(start + i) % pool.length];
    if (state.extraLastUsed.has(pid)) state.extraLastUsed.set(pid, Date.now());
    out.push(toCard(pid));
  }
  state.cursor = (start + out.length) % pool.length;
  saveState();
  state.stats.rotated++;
  return out;
}

// ---------- ⑤ HTTP ----------
/** 跑 Python 脚本拉该账号的真实收藏（返回 {ok, items, ...}，失败也不抛） */
async function collectRemote(limit = '50') {
  return new Promise((resolve) => {
    let buf = '';
    const p = spawn(PYTHON, [`${KS_REPO}/collect_now.py`, String(limit)], {
      cwd: KS_REPO, env: pythonEnv(), windowsHide: true,
    });
    p.stdout.on('data', (d) => { buf += d; });
    p.stderr.on('data', () => {});
    p.on('close', () => {
      try {
        const last = buf.trim().split('\n').pop() || '{}';
        resolve(JSON.parse(last));
      } catch (e) {
        resolve({ ok: false, error: `parse_failed: ${String(e?.message ?? e)}` });
      }
    });
    p.on('error', (e) => resolve({ ok: false, error: String(e?.message ?? e) }));
    setTimeout(() => { try { p.kill(); } catch {} resolve({ ok: false, error: 'collect_timeout' }); }, 60000);
  });
}

/** 登录态个性化推荐：用账号 cookie 拉 feed，合入目录最前；未登录则跳过 */
async function refreshPersonalized(pages = 3) {
  const st = loginState();
  if (!st.loggedIn) {
    if (state.personalized.ids.length) {
      state.personalized = { ids: [], at: 0, userId: '', titles: {} };
      console.log('未登录：已清空个性化推荐');
    }
    return 0;
  }
  try {
    const out = await new Promise((resolve, reject) => {
      const p = spawn(PYTHON, [`${KS_REPO}/feed_personalized.py`, String(pages)], {
        cwd: KS_REPO, env: pythonEnv(), windowsHide: true,
      });
      let buf = '';
      p.stdout.on('data', (d) => { buf += d; });
      p.stderr.on('data', () => {});
      p.on('close', () => resolve(buf));
      p.on('error', reject);
      setTimeout(() => { try { p.kill(); } catch {} reject(new Error('personalized_timeout')); }, 90000);
    });
    const parsed = JSON.parse(out.trim().split('\n').pop() || '{}');
    if (!parsed.ok) throw new Error(parsed.error ?? 'personalized_failed');
    const ids = [];
    const titles = {};
    for (const it of parsed.items ?? []) {
      const pid = String(it.photoId ?? '');
      if (!/^[0-9a-zA-Z]{8,}$/.test(pid)) continue;
      ids.push(pid);
      titles[pid] = { title: it.title, author: it.author };
    }
    state.personalized = { ids, at: Date.now(), userId: String(parsed.userId ?? ''), titles };
    // 立刻把它们排到 rankIds 最前，下一批目录就能看到偏好内容
    state.rankIds = [...new Set([...ids, ...state.rankIds])];
    // 游标归零：否则下一次取样会落在热榜段，用户看不到新拉的个性化内容
    state.cursor = 0;
    console.log(`个性化推荐已更新：${ids.length} 条（userId ${state.personalized.userId}）`);
    pump();
    return ids.length;
  } catch (e) {
    console.error(`个性化推荐刷新失败：${e?.message ?? e}`);
    return 0;
  }
}

const server = createServer(async (req, res) => {
  const url = new URL(req.url ?? '/', 'http://127.0.0.1');
  const json = (code, body, extra = {}) => {
    res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', ...extra });
    res.end(JSON.stringify(body));
  };

  // 敏感接口统一校验口令（KSTV_REQUIRE_TOKEN=1 时生效）
  if (url.pathname.startsWith('/login/') || url.pathname === '/collect' || url.pathname === '/inject') {
    if (!tokenOk(req, url)) return json(401, { error: 'token_required', hint: 'X-KSTV-Token' });
  }

  if (url.pathname === '/health') {
    return json(200, {
      ok: true,
      source: 'public-hotrank+public-ssr',
      topics: state.topics,
      rankIds: state.rankIds.length,
      poolLimit: POOL_LIMIT,
      cursor: state.cursor,
      injected: state.extraIds.length,
      personalized: state.personalized.ids.length,
      personalizedUserId: state.personalized.userId,
      personalizedAgeMs: state.personalized.at ? Date.now() - state.personalized.at : -1,
      cardsReady: readyCards(TARGET_CARDS).length,
      resolving: state.resolving.size,
      skippedNonVideo: state.skip.size,
      coolingDown: state.cooldown.size,
      rankAgeMs: Date.now() - state.rankAt,
      stats: state.stats,
    });
  }

  if (url.pathname === '/catalog.json') {
    if (req.method !== 'GET') return json(405, { error: 'method_not_allowed' }, { Allow: 'GET' });
    try {
      if (Date.now() - state.rankAt >= RANK_TTL_MS) await refreshRank();
    } catch (e) {
      console.error(`热榜刷新失败: ${e.message}`);
      if (!state.rankIds.length) return json(503, { error: 'rank_unavailable', detail: e.message }, { 'Retry-After': '30' });
    }
    // 轮换：每次请求换一批，电视刷新一次就看到新内容
    let cards = readyCards(TARGET_CARDS, true);
    // 冷启动：等第一轮解析完成（最多 12 秒），别让电视看到空目录
    if (cards.length < Math.min(6, TARGET_CARDS)) {
      pump();
      const deadline = Date.now() + 12000;
      while (cards.length < Math.min(6, TARGET_CARDS) && Date.now() < deadline) {
        await new Promise((r) => setTimeout(r, 250));
        cards = readyCards(TARGET_CARDS, false);
      }
    } else {
      pump();
    }
    if (!cards.length) return json(503, { error: 'catalog_unavailable' }, { 'Retry-After': '10' });
    state.stats.served++;
    return json(200, {
      live: [],
      recommended: cards,
      generatedAt: new Date().toISOString(),
      source: 'public-hotrank',
      cursor: state.cursor,
    });
  }

  // 手机自动刷采集到的 photoId 注入这里。**同步校验**：只有能解析出作品（有视频直链）的才入池，
  // 否则快手的 userId 也是 3x… 形态，会大量污染池子并挤掉有效卡。
  if (url.pathname === '/inject' && req.method === 'POST') {
    let raw = '';
    for await (const chunk of req) {
      raw += chunk;
      if (raw.length > 1 << 20) return json(413, { error: 'payload_too_large' });
    }
    let ids = [];
    try {
      const body = JSON.parse(raw || '{}');
      const list = Array.isArray(body.photoIds) ? body.photoIds : [body.photoId];
      ids = list.map((x) => String(x ?? '').trim()).filter((x) => /^[0-9a-zA-Z]{8,}$/.test(x));
    } catch {
      return json(400, { error: 'bad_json' });
    }
    if (!ids.length) return json(400, { error: 'no_valid_photo_id' });

    const MAX_VERIFY = Number(process.env.KSTV_INJECT_VERIFY ?? 80);
    const queue = ids.filter((id) => !state.rankIds.includes(id)).slice(0, MAX_VERIFY);
    const accepted = [];
    const rejected = [];
    let cursor = 0;
    const worker = async () => {
      while (cursor < queue.length) {
        const id = queue[cursor++];
        try {
          const card = await resolvePhoto(id);
          if (!(await urlAlive(card.urls[0]))) throw new Error('直链抽检未通过');
          state.cards.set(id, { ...card, at: Date.now() });
          state.extraIds.unshift(id);
          state.extraLastUsed.set(id, Date.now());
          state.rankIds.unshift(id);
          accepted.push(id);
          state.stats.resolved++;
        } catch (e) {
          if (e?.nonVideo) { state.skip.add(id); state.stats.skipped++; }
          else rejected.push(id);
        }
      }
    };
    await Promise.all(Array.from({ length: 6 }, worker));
    state.stats.injected += accepted.length;
    const evicted = pruneExtras();
    saveState();
    return json(200, {
      accepted: accepted.length,
      rejected: rejected.length,
      duplicated: ids.length - queue.length,
      skippedNonVideo: state.skip.size,
      evicted,
      injectedTotal: state.extraIds.length,
      pool: state.rankIds.length,
    });
  }

  // App 遥测：起播成功/失败、/resolve 结果、目录加载失败原因。只存统计与最近 200 条，不落敏感信息。
  if (url.pathname === '/telemetry') {
    if (req.method === 'POST') {
      let raw = '';
      for await (const chunk of req) {
        raw += chunk;
        if (raw.length > 1 << 16) return json(413, { error: 'payload_too_large' });
      }
      let evt;
      try { evt = JSON.parse(raw || '{}'); } catch { return json(400, { error: 'bad_json' }); }
      const event = String(evt.event ?? '').slice(0, 40) || 'unknown';
      const ok = evt.ok === true;
      const key = `${event}:${ok ? 'ok' : 'fail'}`;
      state.telemetry.counters[key] = (state.telemetry.counters[key] ?? 0) + 1;
      // 失败原因单独聚合：只报次数没法判断是网络、直链过期还是风控
      const reason = typeof evt.reason === 'string' ? evt.reason.slice(0, 160) : '';
      if (!ok && reason) {
        const rk = `reason:${reason.slice(0, 40)}`;
        state.telemetry.counters[rk] = (state.telemetry.counters[rk] ?? 0) + 1;
      }
      state.telemetry.events.push({
        at: new Date().toISOString(),
        event,
        ok,
        photoId: typeof evt.photoId === 'string' ? evt.photoId.slice(0, 40) : undefined,
        ms: Number.isFinite(Number(evt.ms)) ? Number(evt.ms) : undefined,
        reason: typeof evt.reason === 'string' ? evt.reason.slice(0, 160) : undefined,
        platform: typeof evt.platform === 'string' ? evt.platform.slice(0, 20) : undefined,
      });
      if (state.telemetry.events.length > 200) state.telemetry.events.splice(0, state.telemetry.events.length - 200);
      saveState();
      return json(200, { received: true });
    }
    return json(200, {
      counters: state.telemetry.counters,
      recent: state.telemetry.events.slice(-30).reverse(),
    });
  }

  // 收藏同步：盒子和手机共用一份；登录后自动并入该账号在快手上的真实收藏
  if (url.pathname === '/favorites') {
    if (req.method === 'GET' && loginState().loggedIn && Date.now() - (state.lastCollectAt ?? 0) > 10 * 60 * 1000) {
      const remote = await collectRemote('50');
      state.lastCollectAt = Date.now();
      if (remote.ok) {
        for (const it of remote.items ?? []) {
          const existing = state.favorites.get(it.photoId);
          if (existing) {
            if (it.coverUrl) existing.coverUrl = it.coverUrl;
          } else {
            state.favorites.set(it.photoId, {
              title: it.title || '', addedAt: Date.now(), devices: ['kuaishou'],
              source: 'kuaishou', coverUrl: it.coverUrl, author: it.author,
            });
          }
        }
        saveState();
      }
    }
    if (req.method === 'POST') {
      let raw = '';
      for await (const chunk of req) {
        raw += chunk;
        if (raw.length > 1 << 16) return json(413, { error: 'payload_too_large' });
      }
      let body;
      try { body = JSON.parse(raw || '{}'); } catch { return json(400, { error: 'bad_json' }); }
      const photoId = String(body.photoId ?? '').trim();
      if (!/^[0-9a-zA-Z]{8,}$/.test(photoId)) return json(400, { error: 'bad_photo_id' });
      const device = ['tv', 'phone', 'unknown'].includes(body.device) ? body.device : 'unknown';
      const action = body.action === 'remove' ? 'remove' : 'add';

      if (action === 'remove') {
        const cur = state.favorites.get(photoId);
        if (cur) {
          cur.devices = cur.devices.filter((d) => d !== device);
          if (!cur.devices.length) state.favorites.delete(photoId);
        }
      } else {
        const cur = state.favorites.get(photoId);
        const title = typeof body.title === 'string' ? body.title.slice(0, 200) : '';
        if (cur) {
          if (!cur.devices.includes(device)) cur.devices.push(device);
          if (title) cur.title = title;
        } else {
          state.favorites.set(photoId, { title, addedAt: Date.now(), devices: [device] });
        }
      }
      saveState();
      return json(200, { ok: true, total: state.favorites.size });
    }
    const items = [...state.favorites.entries()]
      .map(([photoId, f]) => ({
        photoId, title: f.title, addedAt: f.addedAt, devices: f.devices, source: 'local',
        coverUrl: f.coverUrl || state.cards.get(photoId)?.coverUrl,
      }))
      .sort((a, b) => b.addedAt - a.addedAt)
      .slice(0, 500);
    return json(200, { items });
  }

  

// 登录：启动扫码会话（Python 侧持续刷新二维码，55 秒一轮）
  if (url.pathname === '/login/start' && req.method === 'POST') {
    const st = loginState();
    if (st.loggedIn) return json(200, { ok: true, alreadyLoggedIn: true, userId: st.userId });
    if (!loginProc || loginProc.exitCode !== null) {
      loginProc = spawn(PYTHON, [`${KS_REPO}/login_loop.py`, '1800'], {
        cwd: KS_REPO, env: pythonEnv(), stdio: 'ignore', windowsHide: true,
      });
      loginStartedAt = Date.now();
      loginProc.on('exit', () => { loginProc = null; });
      // 等第一张码出来再返回，避免 App 拿到 404
      for (let i = 0; i < 40 && !existsSync(QR_PNG); i++) await new Promise((r) => setTimeout(r, 500));
    }
    return json(200, { ok: true, qrPng: '/login/qr.png', expiresInSec: 55 });
  }

  // 登录二维码（每轮自动换新，客户端直接拉这张图即可）
  if (url.pathname === '/login/qr.png') {
    if (!existsSync(QR_PNG)) return json(404, { error: 'qr_not_ready' });
    const buf = readFileSync(QR_PNG);
    res.writeHead(200, {
      'Content-Type': 'image/png',
      'Cache-Control': 'no-store, no-cache, must-revalidate',
      'Content-Length': buf.length,
    });
    res.end(buf);
    return;
  }

  // 登录状态轮询
  if (url.pathname === '/login/status') {
    return json(200, loginState());
  }

  // 退出登录：停掉会话进程并清掉 cookie
  if (url.pathname === '/login/logout' && req.method === 'POST') {
    try { if (loginProc) loginProc.kill(); } catch { /* ignore */ }
    loginProc = null;
    try { if (existsSync(KS_COOKIE)) writeFileSync(KS_COOKIE, '{}', 'utf8'); } catch { /* ignore */ }
    return json(200, { ok: true });
  }

  // 该账号在快手侧的**真实收藏**（用登录 cookie 现拉，和本地 /favorites 是两回事）
  if (url.pathname === '/collect') {
    const st = loginState();
    if (!st.loggedIn) return json(401, { ok: false, error: 'not_logged_in' });
    const res = await collectRemote(url.searchParams.get('limit') ?? 50);
    if (res.ok) {
      // 顺手把真实收藏并入本地集合，这样 App 读 /favorites 就能看到
      for (const it of res.items ?? []) {
        if (!state.favorites.has(it.photoId)) {
          state.favorites.set(it.photoId, {
            title: it.title || '',
            addedAt: Date.now(),
            devices: ['kuaishou'],
            source: 'kuaishou',
            coverUrl: it.coverUrl,
            author: it.author,
          });
        } else {
          const cur = state.favorites.get(it.photoId);
          cur.source = cur.source ?? 'kuaishou';
          if (it.coverUrl) cur.coverUrl = it.coverUrl;
        }
      }
      saveState();
    }
    return json(res.ok ? 200 : 502, res);
  }

  // 直播源：公开热门直播（含 HLS 播放地址）。登录态个性化直播需要 live 站独立会话，暂未接入。
  if (url.pathname === '/live') {
    const limit = Math.min(30, Math.max(1, Number(url.searchParams.get('limit') ?? 12)));
    const cacheOk = state.liveCache && Date.now() - state.liveCache.at < 120000;
    if (cacheOk && state.liveCache.limit >= limit) {
      // 缓存可能是更大的一批，按本次请求的数量截断，别把 limit 当摆设
      const cachedItems = (state.liveCache.data.items ?? []).slice(0, limit);
      return json(200, { ...state.liveCache.data, count: cachedItems.length, items: cachedItems, cached: true });
    }
    try {
      const out = await new Promise((resolve, reject) => {
        const p = spawn(PYTHON, [`${KS_REPO}/live_from_home.py`, String(limit)], {
          cwd: KS_REPO, env: pythonEnv(), windowsHide: true,
        });
        let buf = '';
        p.stdout.on('data', (d) => { buf += d; });
        p.stderr.on('data', () => {});
        p.on('close', () => resolve(buf));
        p.on('error', reject);
        setTimeout(() => { try { p.kill(); } catch {} reject(new Error('live_timeout')); }, 90000);
      });
      const parsed = JSON.parse(out.trim().split('\n').pop() || '{}');
      if (!parsed.ok) return json(502, parsed);
      // 只保留有播放地址的房间，避免客户端点了黑屏
      const items = (parsed.items ?? []).filter((x) => x.streamUrl);
      const hasReco = Number(parsed.recoRaw ?? 0) > 0;
      const data = { ok: true, personalized: hasReco, source: parsed.source ?? 'live',
                     count: items.length, recoRaw: parsed.recoRaw ?? 0, items };
      state.liveCache = { at: Date.now(), limit, data };
      return json(200, data);
    } catch (e) {
      // 拿不到时退回上一次缓存，别让电视直接空
      if (state.liveCache) return json(200, { ...state.liveCache.data, cached: true, stale: true });
      return json(502, { ok: false, error: String(e?.message ?? e) });
    }
  }

  // 房间实时快照：在线人数、点赞、弹幕、观众（短连接采集 + 缓存，电视进直播间时拉一次）
  if (url.pathname === '/live/room') {
    const roomId = (url.searchParams.get('roomId') ?? '').trim();
    const eid = (url.searchParams.get('eid') ?? '').trim();
    if (!roomId) return json(400, { ok: false, error: 'roomId_required' });
    const wait = Math.min(15, Math.max(3, Number(url.searchParams.get('wait') ?? 8)));
    state.roomCache = state.roomCache ?? new Map();
    const cached = state.roomCache.get(roomId);
    // 同一房间 45 秒内复用，避免电视反复进出把上游打爆
    if (cached && Date.now() - cached.at < 45000) {
      return json(200, { ...cached.data, cached: true });
    }
    try {
      const out = await new Promise((resolve, reject) => {
        const p = spawn(PYTHON, [`${KS_REPO}/live_room_snapshot.py`, roomId, eid, String(wait)], {
          cwd: KS_REPO, env: pythonEnv(), windowsHide: true,
        });
        let buf = '';
        p.stdout.on('data', (d) => { buf += d; });
        p.stderr.on('data', () => {});
        p.on('close', () => resolve(buf));
        p.on('error', reject);
        setTimeout(() => { try { p.kill(); } catch {} reject(new Error('room_snapshot_timeout')); }, (wait + 20) * 1000);
      });
      const parsed = JSON.parse(out.trim().split('\n').pop() || '{}');
      if (!parsed.ok) return json(502, parsed);
      state.roomCache.set(roomId, { at: Date.now(), data: parsed });
      return json(200, parsed);
    } catch (e) {
      if (cached) return json(200, { ...cached.data, cached: true, stale: true });
      return json(502, { ok: false, error: String(e?.message ?? e) });
    }
  }

  // 实时弹幕流（SSE）：服务端常驻连接，边播边推
  if (url.pathname === '/live/room/stream') {
    const roomId = (url.searchParams.get('roomId') ?? '').trim();
    const eid = (url.searchParams.get('eid') ?? '').trim();
    if (!roomId) return json(400, { ok: false, error: 'roomId_required' });

    state.streams = state.streams ?? new Map();   // roomId -> { proc, file, offset, lastTouch, clients }
    let entry = state.streams.get(roomId);

    // 没有守护进程就起一个
    if (!entry || entry.proc?.exitCode !== null) {
      // 并发上限：客户端滑动列表时可能为每个房间建连，不设限会堆出十几个 python
      const MAX_STREAMS = Number(process.env.KSTV_MAX_STREAMS ?? 3);
      if (state.streams.size >= MAX_STREAMS) {
        // 回收最久没被访问的那个（不动仍有人在看的）
        const idle = [...state.streams.entries()]
          .filter(([, e]) => e.clients === 0)
          .sort((a, b) => (a[1].lastTouch ?? 0) - (b[1].lastTouch ?? 0));
        if (!idle.length) {
          return json(429, { ok: false, error: 'too_many_active_rooms', active: state.streams.size });
        }
        const [victimId, victim] = idle[0];
        try { victim.proc?.kill(); } catch { /* ignore */ }
        state.streams.delete(victimId);
        console.log(`弹幕守护被顶掉（超过 ${MAX_STREAMS} 个）：${victimId}`);
      }
      const file = `C:/kuaishoutv/.tmp/dm_${roomId.replace(/[^A-Za-z0-9_-]/g, '')}.jsonl`;
      try { writeFileSync(file, '', 'utf8'); } catch { /* 允许失败，追加会重建 */ }
      const proc = spawn(PYTHON, [`${KS_REPO}/danmaku_daemon.py`, roomId, eid, file, '30'], {
        cwd: KS_REPO, env: pythonEnv(), stdio: 'ignore', windowsHide: true,
      });
      entry = { proc, file, offset: 0, lastTouch: Date.now(), clients: 0 };
      state.streams.set(roomId, entry);
      proc.on('exit', () => {
        const cur = state.streams.get(roomId);
        if (cur?.proc === proc) state.streams.delete(roomId);
      });
    }
    entry.clients++;
    entry.lastTouch = Date.now();

    res.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-Accel-Buffering': 'no',
    });
    res.write(`retry: 3000\n\n`);
    res.write(`data: ${JSON.stringify({ kind: 'open', roomId })}\n\n`);

    const readNew = () => {
      if (!existsSync(entry.file)) return;
      let buf;
      try { buf = readFileSync(entry.file); } catch { return; }
      if (buf.length <= entry.offset) return;
      const chunk = buf.subarray(entry.offset).toString('utf8');
      entry.offset = buf.length;
      for (const line of chunk.split('\n')) {
        const t = line.trim();
        if (t) res.write(`data: ${t}\n\n`);
      }
    };

    const timer = setInterval(() => {
      try { readNew(); res.write(': ping\n\n'); } catch { /* 客户端可能已断开 */ }
    }, 1000);

    const cleanup = () => {
      clearInterval(timer);
      entry.clients = Math.max(0, entry.clients - 1);
      entry.lastTouch = Date.now();
      try { res.end(); } catch { /* ignore */ }
    };
    req.on('close', cleanup);
    req.on('error', cleanup);
    return;
  }

  // 播放前单条现解析：解决"目录里直链已过期"的场景
  if (url.pathname === '/resolve') {
    const photoId = (url.searchParams.get('photoId') ?? '').replace(/^ks-/, '');
    if (!/^[0-9a-zA-Z]{8,}$/.test(photoId)) return json(400, { error: 'bad_photo_id' });
    try {
      const card = await resolvePhoto(photoId);
      state.cards.set(photoId, { ...card, at: Date.now() });
      return json(200, { id: `ks-${photoId}`, title: card.title, coverUrl: card.coverUrl, streamUrls: card.urls });
    } catch (e) {
      return json(502, { error: 'resolve_failed', detail: e.message });
    }
  }

  return json(404, { error: 'not_found' });
});

loadState();
loadOrCreateToken();

server.listen(PORT, HOST, async () => {
  console.log(`推荐源服务已启动 http://${HOST}:${PORT}/catalog.json`);
  try {
    const n = await refreshRank();
    console.log(`热榜已加载：话题 ${state.topics} 个 / photoId ${n} 条`);
    pump();
    // 已登录的话立刻把个性化推荐灌进来，不然要等 5 分钟定时器
    refreshPersonalized().catch(() => {});
  } catch (e) {
    console.error(`首次热榜加载失败：${e.message}（服务继续运行，会在请求时重试）`);
  }
});

setInterval(() => { refreshRank().then(() => pump()).catch(() => {}); }, RANK_TTL_MS);
setInterval(() => { refreshPersonalized().catch(() => {}); }, Number(process.env.KSTV_PERSONALIZED_TTL_MS ?? 5 * 60 * 1000));

// 弹幕守护进程回收：无客户端且 5 分钟没被访问就停掉，别让 python 越积越多
setInterval(() => {
  if (!state.streams) return;
  const now = Date.now();
  for (const [roomId, entry] of state.streams) {
    if (entry.clients > 0) continue;
    if (now - (entry.lastTouch ?? 0) < 5 * 60 * 1000) continue;
    try { entry.proc?.kill(); } catch { /* ignore */ }
    state.streams.delete(roomId);
    console.log(`弹幕守护已回收：${roomId}`);
  }
}, 60 * 1000);
