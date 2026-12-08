// probe-scroll.mjs — 验证「恢复真机视口 + CDP 合成滚动手势」能否触发快手 feed 翻页
const PC_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
if (!page) { console.error('无快手页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const feedHits = [];

ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const u = m.params.response.url ?? '';
    if (/\/rest\/v\/(feed|photo\/hot)/.test(u)) feedHits.push({ url: u, t: Date.now() });
  }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

await send('Network.enable');
await send('Page.enable');

// 恢复真机视口（但保留 PC UA，这样仍是桌面版 feed），页面在手机上就能正常显示
await send('Emulation.setDeviceMetricsOverride', {
  width: 1080, height: 2200, deviceScaleFactor: 2.625, mobile: true,
  screenOrientation: { type: 'portraitPrimary', angle: 0 },
});
console.log('视口已恢复真机尺寸 1080x2200 @2.625x（UA 仍为 PC，页面保持桌面版 feed）');

const before = feedHits.length;
console.log(`基线：已捕获 feed 请求 ${before} 个`);

for (let i = 1; i <= 4; i++) {
  // 合成滚动：CDP 会当作真实输入派发，比 adb input swipe 更可靠
  const r = await send('Input.synthesizeScrollGesture', {
    x: 540, y: 1600, xDistance: 0, yDistance: -1100,
    speed: 1800, gestureSourceType: 'touch', repeatCount: 0,
  });
  if (r.error) console.log(`  滚动 ${i} 出错: ${r.error.message}`);
  await new Promise((res) => setTimeout(res, 2800));

  const dom = await send('Runtime.evaluate', {
    expression: `(() => {
      const rx = /3x[a-z0-9]{10,}/g;
      const ids = [...new Set(document.documentElement.innerHTML.match(rx) || [])];
      const vids = document.querySelectorAll('video').length;
      return { ids: ids.length, vids, scrollY: Math.round(window.scrollY || 0) };
    })()`,
    returnByValue: true,
  });
  const v = dom.result?.result?.value ?? {};
  console.log(`  第 ${i} 次滚动 → feed 请求累计 ${feedHits.length}（本轮 +${feedHits.length - before}），DOM id ${v.ids}，video ${v.vids}`);
}

console.log(`\n结论：feed 请求 ${feedHits.length > before ? '✅ 有新增，滚动能触发翻页' : '❌ 无新增，滚动未触发翻页'}`);
for (const h of feedHits.slice(-3)) console.log('  ' + h.url.slice(0, 100));
ws.close();