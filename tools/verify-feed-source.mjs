// verify-feed-source.mjs — 校验 /catalog.json 的真实性：卡片数、字段、直链可用性
const base = process.argv[2] ?? 'http://127.0.0.1:8787';

const t0 = Date.now();
const resp = await fetch(`${base}/catalog.json`, { signal: AbortSignal.timeout(30000) });
const ms = Date.now() - t0;
const body = await resp.json();
const cards = body.recommended ?? [];
console.log(`GET /catalog.json → HTTP ${resp.status}  耗时 ${ms}ms  卡片 ${cards.length} 张  来源 ${body.source ?? '-'}`);

const bad = cards.filter((c) => !/^ks-[0-9a-zA-Z]+$/.test(c.id ?? '') || !c.title || !Array.isArray(c.streamUrls) || !c.streamUrls.length);
console.log(`字段完整性：异常 ${bad.length} 张${bad.length ? ' → ' + JSON.stringify(bad.slice(0, 2)) : ''}`);
console.log('前 3 张：');
for (const c of cards.slice(0, 3)) {
  console.log(`  ${c.id}  「${c.title.slice(0, 28)}」  直链 ${c.streamUrls.length} 条  封面 ${c.coverUrl ? '有' : '无'}`);
}

let ok = 0;
const sample = cards.slice(0, 5);
for (const c of sample) {
  const url = c.streamUrls[0];
  try {
    const r = await fetch(url, { headers: { Range: 'bytes=0-1' }, signal: AbortSignal.timeout(10000) });
    await r.arrayBuffer().catch(() => {});
    const alive = r.status === 206 || r.status === 200;
    if (alive) ok++;
    console.log(`  直链抽检 ${c.id}: HTTP ${r.status} ${r.headers.get('content-type')} ${r.headers.get('content-range') ?? ''} host=${new URL(url).host}`);
  } catch (e) {
    console.log(`  直链抽检 ${c.id}: 失败 ${e.message}`);
  }
}
console.log(`\n直链可用 ${ok}/${sample.length}；目录大小 ${(JSON.stringify(body).length / 1024).toFixed(0)} KB（电视端上限 2048 KB）`);

// /resolve 单条现解析
const one = cards[0];
const t1 = Date.now();
const rr = await fetch(`${base}/resolve?photoId=${one.id}`, { signal: AbortSignal.timeout(25000) });
const rj = await rr.json();
console.log(`\nGET /resolve?photoId=${one.id} → HTTP ${rr.status}  耗时 ${Date.now() - t1}ms  直链 ${(rj.streamUrls ?? []).length} 条`);