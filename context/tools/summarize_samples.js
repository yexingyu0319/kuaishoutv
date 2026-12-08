// summarize_samples.js — 汇总快手侧两份真实响应样本的字段特征
const fs = require('fs');
const rd = (p) => JSON.parse(fs.readFileSync(p, 'utf8').replace(/^\uFEFF/, ''));

const g = rd('C:/kuaishoutv/samples/graphql-visionHotRank-响应.json');
const it = g.data.visionHotRank.items;
console.log('visionHotRank: result=' + g.data.visionHotRank.result +
  ' topics=' + it.length +
  ' photoIds=' + it.reduce((a, b) => a + b.photoIds.length, 0));

const s = rd('C:/kuaishoutv/samples/ssr-INIT_STATE-响应.json');
const k = Object.keys(s);
console.log('INIT_STATE: topKeys=' + k.length + ' sampleKey=' + k[0].slice(0, 24));
const flat = JSON.stringify(s);
for (const marker of ['mainMvUrls', 'manifest', 'clientCacheKey', 'adaptationSet', 'qualityLabel']) {
  console.log('  ' + marker + '=' + flat.includes(marker));
}
const m = flat.match(/https:\/\/[^"]{5,200}\.mp4[^"]{0,120}/);
console.log('mp4 sample=' + (m ? m[0].slice(0, 110) : 'none'));