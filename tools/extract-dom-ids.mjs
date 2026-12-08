// extract-dom-ids.mjs — 从手机 Chrome 当前页面抽取所有 photoId 候选并存盘
// 用法： node extract-dom-ids.mjs [输出文件=.tmp/dom-ids.json]
import { writeFileSync } from 'node:fs';

const out = process.argv[2] ?? 'C:/kuaishoutv/.tmp/dom-ids.json';
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((t) => t.type === 'page' && /kuaishou/.test(t.url ?? ''));
if (!page) { console.error('无快手页面'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pend = new Map();
ws.addEventListener('message', (ev) => {
  let m; try { m = JSON.parse(ev.data); } catch { return; }
  if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); }
});
const send = (method, params = {}) => {
  const id = ++seq;
  ws.send(JSON.stringify({ id, method, params }));
  return new Promise((r) => pend.set(id, r));
};

const expr = `(() => {
  const rx = /3x[a-z0-9]{10,}/g;
  const fromLink = new Set(), fromHtml = new Set(), fromAttr = new Set();
  for (const el of document.querySelectorAll('a[href]')) {
    const m = (el.getAttribute('href') || '').match(rx); if (m) m.forEach(x => fromLink.add(x));
  }
  for (const el of document.querySelectorAll('[data-photo-id],[data-id],[data-item-id]')) {
    const v = (el.getAttribute('data-photo-id') || el.getAttribute('data-id') || el.getAttribute('data-item-id') || '');
    const m = v.match(rx); if (m) m.forEach(x => fromAttr.add(x));
  }
  const html = document.documentElement.innerHTML;
  (html.match(rx) || []).forEach(x => fromHtml.add(x));
  return { fromLink: [...fromLink].slice(0, 40), fromAttr: [...fromAttr].slice(0, 40), fromHtml: [...fromHtml].slice(0, 80) };
})()`;

const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true });
const v = r.result?.result?.value ?? { fromLink: [], fromAttr: [], fromHtml: [] };
console.log(`链接 ${v.fromLink.length} | 属性 ${v.fromAttr.length} | HTML ${v.fromHtml.length}`);
const all = [...new Set([...v.fromLink, ...v.fromAttr, ...v.fromHtml])];
writeFileSync(out, JSON.stringify(all));
console.log(`写出 ${all.length} 个到 ${out}`);
console.log('样例:', all.slice(0, 6).join(', '));
ws.close();