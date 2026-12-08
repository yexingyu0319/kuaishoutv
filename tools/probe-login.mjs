// probe-login.mjs — 验证手机 Chrome 打开快手网页版能否弹出登录二维码（账号体系的前提）
const PORT = 9222;
const DEV = process.argv[2] ?? '3A280DLJH000F4';
const ADB = 'C:\\Android\\platform-tools\\adb.exe';
const { execFile } = await import('node:child_process');
const { promisify } = await import('node:util');
const run = promisify(execFile);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const focus = async () => {
  const { stdout } = await run(ADB, ['-s', DEV, 'shell', 'dumpsys window | grep mCurrentFocus']).catch(() => ({ stdout: '' }));
  return /mCurrentFocus=Window\{[^}]*?\s(\S+\/\S+)\}/.exec(stdout ?? '')?.[1] ?? '';
};

// 确保 Chrome 在前台
if (!(await focus()).includes('com.android.chrome')) {
  await run(ADB, ['-s', DEV, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'https://www.kuaishou.com/']).catch(() => {});
  await sleep(6000);
}

const pages = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).filter((t) => t.type === 'page');
const page = pages.find((t) => /kuaishou/.test(t.url ?? '')) ?? pages[0];
if (!page) { console.error('无页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const urls = new Map();
const apiCalls = [];
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const u = m.params.response?.url ?? '';
    urls.set(m.params.requestId, u);
    if (/\/rest\/|\/graphql|login|qr|scan/.test(u)) apiCalls.push({ url: u, status: m.params.response?.status });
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
await send('Emulation.setUserAgentOverride', { userAgent: '' });   // 用手机原生 UA，别伪装桌面
await send('Page.bringToFront', {}, 8000).catch(() => {});

// 依次尝试：首页（通常右上角有登录入口）、个人信息页（强制登录）
for (const target of ['https://www.kuaishou.com/', 'https://www.kuaishou.com/profile']) {
  try {
    await send('Page.navigate', { url: `${target}?r=${Date.now()}` }, 30000);
  } catch (e) { console.log(`导航 ${target} 失败: ${e.message}`); continue; }
  await sleep(8000);

  const info = await send('Runtime.evaluate', {
    expression: `(() => {
      const txt = (document.body?.innerText || '').replace(/\\s+/g, ' ');
      return {
        href: location.href, title: document.title,
        hasLoginText: /登录|扫码|二维码/.test(txt),
        qrImgs: [...document.querySelectorAll('img,canvas')].filter(e => {
          const r = e.getBoundingClientRect();
          return r.width >= 80 && r.width <= 400 && r.height >= 80 && r.height <= 400;
        }).length,
        loginBtns: [...document.querySelectorAll('button,div,span,a')].filter(e => {
          const t = (e.textContent || '').trim();
          return /^(登录|立即登录|扫码登录)$/.test(t) && e.childElementCount <= 2;
        }).length,
        textSample: txt.slice(0, 160),
        cookieHasSession: /kuaishou\\.web\\.cp\\.api_st|userId|passToken/.test(document.cookie || ''),
      };
    })()`,
    returnByValue: true,
  });
  const v = info.result?.result?.value ?? {};
  console.log(`\n[${target}]`);
  console.log(`  href=${v.href}  title=${v.title}`);
  console.log(`  含登录字样=${v.hasLoginText}  登录按钮=${v.loginBtns}  二维码候选元素=${v.qrImgs}  已登录cookie=${v.cookieHasSession}`);
  console.log(`  正文: ${v.textSample}`);
}

console.log(`\n相关接口调用 ${apiCalls.length} 个：`);
for (const c of apiCalls.slice(-6)) console.log(`  ${c.status} ${c.url.slice(0, 88)}`);
ws.close();