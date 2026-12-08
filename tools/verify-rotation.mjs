// verify-rotation.mjs — 验证目录轮换与注入：连续请求是否换批、注入是否进池
const base = process.argv[2] ?? 'http://127.0.0.1:8787';

async function get() {
  const r = await fetch(`${base}/catalog.json`, { signal: AbortSignal.timeout(30000) });
  const b = await r.json();
  return { ids: (b.recommended ?? []).map((c) => c.id), cards: b.recommended ?? [], cursor: b.cursor };
}

const runs = [];
for (let i = 0; i < 3; i++) runs.push(await get());

console.log(`第1批: ${runs[0].ids.length} 卡  cursor=${runs[0].cursor}`);
console.log(`第2批: ${runs[1].ids.length} 卡  cursor=${runs[1].cursor}`);
console.log(`第3批: ${runs[2].ids.length} 卡  cursor=${runs[2].cursor}`);

const overlap = (a, b) => a.filter((x) => b.includes(x)).length;
console.log(`\n1∩2 重叠 ${overlap(runs[0].ids, runs[1].ids)} 张 / 1∩3 重叠 ${overlap(runs[0].ids, runs[2].ids)} 张（0 = 完全换批）`);
console.log(`第2批前 3 条: ${runs[1].ids.slice(0, 3).join(', ')}`);
console.log(`轮换判定: ${overlap(runs[0].ids, runs[1].ids) === 0 ? '✅ 生效，每次刷新都是新内容' : '❌ 仍在重复'}`);

// 注入验证：把手机上刷到的一条 photoId 注入
const probe = runs[1].cards[0]?.id ?? '';
console.log(`\n注入测试源 id: ${probe}`);
const inj = await fetch(`${base}/inject`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ photoIds: ['3xrtd2rrxh5hbey'] }),
  signal: AbortSignal.timeout(15000),
});
console.log(`POST /inject → HTTP ${inj.status} ${await inj.text()}`);

const health = await (await fetch(`${base}/health`, { signal: AbortSignal.timeout(10000) })).json();
console.log(`注入后 health: pool=${health.rankIds} injected=${health.injected} resolved=${health.stats.resolved} rotated=${health.stats.rotated}`);