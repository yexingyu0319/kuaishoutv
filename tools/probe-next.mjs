// probe-next.mjs — 点击页面自己的「下一条」，看能否触发新 feed 请求
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
if (!page) { console.error('无快手页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
const feedReqs = [];

ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
  if (m.method === 'Network.responseReceived') {
    const u = m.params.response.url ?? '';
    if (/\/rest\/v\/feed|\/rest\/v\/photo\/hot|feed\/hot/.test(u)) feedReqs.push(u);
  }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

await send('Network.enable');

// 先看当前 DOM 里 20 个 slide 能直接抠出多少 id（不依赖翻页）
const domProbe = await send('Runtime.evaluate', {
  expression: `(() => {
    const rx = /3x[a-z0-9]{10,}/g;
    const slides = [...document.querySelectorAll('.swiper-slide')];
    const perSlide = slides.map(s => {
      const blob = s.outerHTML;
      return [...new Set(blob.match(rx) || [])];
    });
    return { slides: slides.length, withIds: perSlide.filter(x => x.length).length,
             ids: [...new Set(perSlide.flat())] };
  })()`,
  returnByValue: true,
});
const dv = domProbe.result?.result?.value ?? {};
console.log(`DOM 现状：${dv.slides} 个 slide，其中 ${dv.withIds} 个含 id，共 ${(dv.ids || []).length} 个唯一 id`);
console.log('样例:', (dv.ids || []).slice(0, 5).join(', '));

// 点「下一条」
for (let i = 1; i <= 3; i++) {
  const before = feedReqs.length;
  const click = await send('Runtime.evaluate', {
    expression: `(() => {
      const el = document.querySelector('.next-btn .next') || document.querySelector('.next');
      if (!el) return 'no-button';
      const r = el.getBoundingClientRect();
      el.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
      el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }));
      el.dispatchEvent(new MouseEvent('click', { bubbles: true, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2 }));
      return 'clicked ' + el.className;
    })()`,
    returnByValue: true,
  });
  await new Promise((r) => setTimeout(r, 3000));
  const after = feedReqs.length;
  console.log(`第 ${i} 次点击 → ${click.result?.result?.value} | 新增 feed 请求 ${after - before}（累计 ${after}）`);
  if (after > before) console.log('   ' + feedReqs[after - 1].slice(0, 110));
}
ws.close();