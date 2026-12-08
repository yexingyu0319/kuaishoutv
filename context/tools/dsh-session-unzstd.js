// dsh-session-unzstd.js — DSH 会话文件解压
// 用法： node dsh-session-unzstd.js <session.v4.jsonl.zstd> <输出.jsonl>
// 说明： DSH 每次写入追加一个 zstd 帧（多帧文件），按帧魔数 28 B5 2F FD 拆分后逐帧解压。
// 依赖： Node >= 22（zlib.zstdDecompressSync）。本机可用 DSH 自带 node：
//   "C:\Users\yexingyu\AppData\Local\Programs\DeepSeek Harness\resources\runtime\primary-runtime\dependencies\node\bin\node.exe"
const fs = require('fs');
const zlib = require('zlib');

const [inPath, outPath] = process.argv.slice(2);
if (!inPath || !outPath) {
  console.error('usage: node dsh-session-unzstd.js <in.zstd> <out.jsonl>');
  process.exit(2);
}
const buf = fs.readFileSync(inPath);
const MAGIC = Buffer.from([0x28, 0xb5, 0x2f, 0xfd]);

const offsets = [];
let i = 0;
while ((i = buf.indexOf(MAGIC, i)) !== -1) { offsets.push(i); i += 4; }

const parts = [];
let start = offsets[0];
let cur = 0;
let frames = 0;
let skipped = 0;
while (cur < offsets.length) {
  const next = cur + 1 < offsets.length ? offsets[cur + 1] : buf.length;
  try {
    parts.push(zlib.zstdDecompressSync(buf.subarray(start, next)));
    frames++;
    start = next;
    cur += 1;
  } catch {
    // 该魔数出现在负载内部，不是真正的帧边界
    skipped++;
    cur += 1;
  }
}
if (start < buf.length) {
  try { parts.push(zlib.zstdDecompressSync(buf.subarray(start))); frames++; } catch {}
}
fs.writeFileSync(outPath, Buffer.concat(parts));
const text = fs.readFileSync(outPath, 'utf8');
console.log(JSON.stringify({ frames, skippedMagic: skipped, bytes: text.length, lines: text.split('\n').filter(Boolean).length }));