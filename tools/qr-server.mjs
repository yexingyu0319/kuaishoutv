// qr-server.mjs — 把二维码和扫码页用本地 HTTP 服务暴露出去（file:// 下 HEAD/查询参数不可用）
// 端口 8790：/  → 扫码页；/qr.png → 当前二维码（no-store）；/status → 登录进度
import { createServer } from 'node:http';
import { readFileSync, existsSync, statSync } from 'node:fs';

const PORT = Number(process.env.KSTV_QR_PORT ?? 8790);
const DIR = 'C:/kuaishoutv/.tmp/ref-spider/KuaiShou-Spider-3ef36e335f87a31fe453bc6e0572435c0034902f';
const QR = process.env.KSTV_QR_FILE ?? `${DIR}/qr_live.png`;
const COOKIE = `${DIR}/cookie.json`;
const LOG = 'C:/kuaishoutv/.tmp/qr-loop.log';

const page = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>快手扫码登录</title>
<style>
html,body{margin:0;height:100%;background:#101114;color:#e8e8e8;font-family:"Microsoft YaHei",system-ui,sans-serif;
display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px}
h1{font-size:20px;margin:0;font-weight:600}
.frame{background:#fff;padding:14px;border-radius:12px;box-shadow:0 8px 30px rgba(0,0,0,.5)}
img{width:400px;height:400px;display:block;image-rendering:pixelated}
.hint{font-size:13px;color:#9aa0a6}.meta{font-size:12px;color:#6b7280;font-variant-numeric:tabular-nums}
.done{color:#34d399;font-weight:600;font-size:16px}
</style></head><body>
<h1>用「快手 App」扫这个二维码</h1>
<div class="frame"><img id="qr" src="/qr.png" alt="二维码"></div>
<div class="hint">二维码每 55 秒自动换新，本页会自动跟随，随时扫都可以</div>
<div class="meta" id="meta">加载中…</div>
<script>
const img=document.getElementById('qr'),meta=document.getElementById('meta');
let n=0;
async function tick(){
  try{
    const r=await fetch('/status',{cache:'no-store'});
    const s=await r.json();
    if(s.loggedIn){meta.innerHTML='<span class="done">✅ 已登录，可以关闭本页</span>';return;}
    img.src='/qr.png?t='+Date.now();
    n++;
    meta.textContent='二维码已就绪 · 轮次 '+s.round+' · 剩余 '+(s.remainSec>0?s.remainSec:0)+'s · 页面刷新 '+n+' 次';
  }catch(e){meta.textContent='等待二维码服务…';}
  setTimeout(tick,2500);
}
tick();
</script></body></html>`;

createServer((req, res) => {
  const url = new URL(req.url ?? '/', 'http://127.0.0.1');
  if (url.pathname === '/status') {
    let round = 0, remainSec = 0;
    try {
      const lines = readFileSync(LOG, 'utf8').split('\n');
      round = lines.filter((l) => /第 \d+ 轮/.test(l)).length;
      const qrAge = existsSync(QR) ? (Date.now() - statSync(QR).mtimeMs) / 1000 : 999;
      remainSec = Math.max(0, Math.round(55 - qrAge));
    } catch { /* ignore */ }
    const loggedIn = existsSync(COOKIE);
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    res.end(JSON.stringify({ loggedIn, round, remainSec }));
    return;
  }
  if (url.pathname === '/qr.png') {
    if (!existsSync(QR)) { res.writeHead(404).end('no qr yet'); return; }
    const buf = readFileSync(QR);
    res.writeHead(200, { 'Content-Type': 'image/png', 'Cache-Control': 'no-store, no-cache, must-revalidate', 'Content-Length': buf.length });
    res.end(buf);
    return;
  }
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(page);
}).listen(PORT, '127.0.0.1', () => console.log(`扫码页已启动 http://127.0.0.1:${PORT}/`));