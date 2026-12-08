// scan_apk_strings.js — 在 APK 内部（解压后的 entry）按字节搜索标记字符串
// 用法： node scan_apk_strings.js <apk> <marker1,marker2,...>
const fs = require('fs');
const zlib = require('zlib');

const apk = process.argv[2];
const markers = process.argv[3].split(',');
const buf = fs.readFileSync(apk);

// 简易 zip 目录遍历：读 EOCD -> 中央目录
function findEOCD(b) {
  for (let i = b.length - 22; i >= 0 && i > b.length - 70000; i--) {
    if (b.readUInt32LE(i) === 0x06054b50) return i;
  }
  return -1;
}
const eocd = findEOCD(buf);
const cdCount = buf.readUInt16LE(eocd + 10);
let off = buf.readUInt32LE(eocd + 16);

const hits = Object.fromEntries(markers.map((m) => [m, 0]));
const perEntry = {};
for (let n = 0; n < cdCount; n++) {
  if (buf.readUInt32LE(off) !== 0x02014b50) break;
  const nameLen = buf.readUInt16LE(off + 28);
  const extraLen = buf.readUInt16LE(off + 30);
  const commentLen = buf.readUInt16LE(off + 32);
  const method = buf.readUInt16LE(off + 10);
  const compressedSize = buf.readUInt32LE(off + 20);
  const localOff = buf.readUInt32LE(off + 42);
  const name = buf.subarray(off + 46, off + 46 + nameLen).toString('utf8');

  if (/\.(dex|js|json|so)$/i.test(name) && compressedSize > 0) {
    const lNameLen = buf.readUInt16LE(localOff + 26);
    const lExtraLen = buf.readUInt16LE(localOff + 28);
    const dataStart = localOff + 30 + lNameLen + lExtraLen;
    const raw = buf.subarray(dataStart, dataStart + compressedSize);
    let data;
    try { data = method === 0 ? raw : zlib.inflateRawSync(raw); } catch { data = null; }
    if (data) {
      for (const m of markers) {
        const needle = Buffer.from(m, 'utf8');
        let idx = -1;
        let c = 0;
        while ((idx = data.indexOf(needle, idx + 1)) !== -1) c++;
        if (c) {
          hits[m] += c;
          perEntry[name] = perEntry[name] || {};
          perEntry[name][m] = c;
        }
      }
    }
  }
  off += 46 + nameLen + extraLen + commentLen;
}
console.log(JSON.stringify({ hits, perEntry }, null, 1));