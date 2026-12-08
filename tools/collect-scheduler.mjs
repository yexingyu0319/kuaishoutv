// collect-scheduler.mjs — 手机采集常驻调度：每 N 分钟采一轮并注入推荐源
// 用法： node collect-scheduler.mjs
// 环境变量：
//   KSTV_COLLECT_INTERVAL_MS  采集间隔，默认 600000（10 分钟）
//   KSTV_COLLECT_ROUNDS       每轮重载次数，默认 5
//   KSTV_COLLECT_DEVICE       手机序列号，默认 3A280DLJH000F4
//   KSTV_COLLECT_LOG          日志文件，默认 C:/kuaishoutv/.tmp/collect-scheduler.log
//   KSTV_COLLECT_FORCE=1      忽略"前台不是 Chrome 就跳过"的保护
//
// 保护逻辑：手机前台不是 Chrome 时跳过本轮，避免打断用户正常使用手机。
import { spawn } from 'node:child_process';
import { appendFileSync } from 'node:fs';

const INTERVAL = Number(process.env.KSTV_COLLECT_INTERVAL_MS ?? 10 * 60 * 1000);
const ROUNDS = String(process.env.KSTV_COLLECT_ROUNDS ?? 5);
const DEV = process.env.KSTV_COLLECT_DEVICE ?? '3A280DLJH000F4';
const LOG = process.env.KSTV_COLLECT_LOG ?? 'C:/kuaishoutv/.tmp/collect-scheduler.log';
const FORCE = process.env.KSTV_COLLECT_FORCE === '1';
const ADB = 'C:\\Android\\platform-tools\\adb.exe';
const SCRIPT = 'C:/kuaishoutv/tools/collect-phone-feed.mjs';

const log = (msg) => {
  const line = `[${new Date().toISOString()}] ${msg}`;
  console.log(line);
  try { appendFileSync(LOG, line + '\n'); } catch {}
};

const exec = (file, args) => new Promise((resolve) => {
  const p = spawn(file, args, { windowsHide: true });
  let out = '', err = '';
  p.stdout.on('data', (d) => { out += d; });
  p.stderr.on('data', (d) => { err += d; });
  p.on('close', (code) => resolve({ code, out, err }));
  p.on('error', (e) => resolve({ code: -1, out: '', err: String(e) }));
});

async function phoneIdle() {
  // dumpsys window 的 mCurrentFocus 比 dumpsys activity 的 mResumedActivity 稳（后者常被省略）
  const { out } = await exec(ADB, ['-s', DEV, 'shell', 'dumpsys window | grep mCurrentFocus']);
  const m = /mCurrentFocus=Window\{[^}]*?\s(\S+\/\S+)\}/.exec(out ?? '');
  const top = m?.[1] ?? '';
  return { top, isChrome: top.includes('com.android.chrome') };
}

let running = false;
let roundNo = 0;
let skippedStreak = 0;
let feedFails = 0;
const GUARD_FEED = process.env.KSTV_GUARD_FEED === '1';
const FEED_HEALTH = process.env.KSTV_FEED_HEALTH ?? 'http://127.0.0.1:8787/health';
const AUTO_TAKEOVER_AFTER = Number(process.env.KSTV_AUTO_TAKEOVER_AFTER ?? 3);   // 连续跳过几轮后自动把 Chrome 拉前台

/** 顺带看守推荐源：连续 3 次不可用就重新拉起，否则电视会直接断源 */
async function guardFeed() {
  if (!GUARD_FEED) return;
  try {
    const r = await fetch(FEED_HEALTH, { signal: AbortSignal.timeout(5000) });
    if (r.ok) { if (feedFails) log('推荐源恢复可用'); feedFails = 0; return; }
  } catch { /* 连不上 */ }
  feedFails++;
  log(`推荐源不可用（连续 ${feedFails}/3）`);
  if (feedFails < 3) return;
  feedFails = 0;
  log('尝试重新拉起 feed-source.mjs');
  try {
    const child = spawn(process.execPath, ['C:/kuaishoutv/tools/feed-source.mjs'], {
      cwd: 'C:/kuaishoutv',
      detached: true,
      stdio: 'ignore',
      env: { ...process.env, KSTV_FEED_HOST: process.env.KSTV_FEED_HOST ?? '0.0.0.0' },
    });
    child.unref();
    log(`已拉起 feed-source.mjs（pid ${child.pid}）`);
    await new Promise((r) => setTimeout(r, 8000));
  } catch (e) {
    log(`拉起失败：${e?.message ?? e}`);
  }
}

async function oneRound() {
  if (running) { log('上一轮仍在跑，跳过'); return; }
  running = true;
  roundNo++;
  try {
    await guardFeed();
    const { top, isChrome } = await phoneIdle();
    if (!isChrome && !FORCE) {
      skippedStreak++;
      if (skippedStreak >= AUTO_TAKEOVER_AFTER) {
        // 连续跳过太多次：主动把 Chrome 拉到前台采集一轮（只在用户没在用手机时才有意义）
        log(`已连续跳过 ${skippedStreak} 轮（前台 ${top || '未知'}），尝试把 Chrome 拉前台接管一次`);
        await exec(ADB, ['-s', DEV, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'https://www.kuaishou.com/new-reco']);
        await new Promise((r) => setTimeout(r, 5000));
        skippedStreak = 0;
      } else {
        log(`第 ${roundNo} 轮跳过：手机前台是 ${top || '未知'}，不打断使用（连续跳过 ${skippedStreak}/${AUTO_TAKEOVER_AFTER}）`);
        return;
      }
    } else {
      skippedStreak = 0;
    }
    log(`第 ${roundNo} 轮开始（前台 ${top}，重载 ${ROUNDS} 次）`);
    const { code, out, err } = await exec(process.execPath, [SCRIPT, ROUNDS, DEV]);
    const progress = (out ?? '').split('\n').filter((l) => /新增|注入|采集完成/.test(l)).slice(-4).map((l) => l.trim());
    const injected = /accepted[":\s]+(\d+)/.exec(out ?? '')?.[1] ?? '?';
    if (code === 0) log(`第 ${roundNo} 轮完成：accepted=${injected} | ${progress.join(' / ')}`);
    else log(`第 ${roundNo} 轮失败(code=${code})：${(err || out).slice(0, 300)}`);
  } catch (e) {
    log(`第 ${roundNo} 轮异常：${e?.message ?? e}`);
  } finally {
    running = false;
  }
}

log(`手机采集调度启动：间隔 ${Math.round(INTERVAL / 60000)} 分钟，每轮 ${ROUNDS} 次重载，设备 ${DEV}`);
await oneRound();
setInterval(oneRound, INTERVAL);