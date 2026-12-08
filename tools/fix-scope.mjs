// fix-scope.mjs — 把误插在 HTTP 回调内的 refreshPersonalized 移到模块顶层
import { readFileSync, writeFileSync } from 'node:fs';

const P = 'C:/kuaishoutv/tools/feed-source.mjs';
let src = readFileSync(P, 'utf8');

const marker = 'async function refreshPersonalized(pages = 3) {';
const start = src.indexOf(marker);
if (start < 0) { console.error('未找到函数'); process.exit(1); }

// 从函数起始做括号匹配，找到函数体结束位置
const braceStart = src.indexOf('{', start);
let depth = 0, end = -1;
for (let i = braceStart; i < src.length; i++) {
  const c = src[i];
  if (c === '{') depth++;
  else if (c === '}') {
    depth--;
    if (depth === 0) { end = i + 1; break; }
  }
}
if (end < 0) { console.error('括号不匹配'); process.exit(1); }

// 连带函数上方的注释块一起搬走
let moveStart = start;
const before = src.lastIndexOf('\n', start - 1);
const prevLine = src.slice(src.lastIndexOf('\n', before - 1) + 1, before);
if (prevLine.trim().startsWith('/**')) {
  const docStart = src.lastIndexOf('/**', start);
  if (docStart >= 0) moveStart = docStart;
}

const block = src.slice(moveStart, end);
src = src.slice(0, moveStart) + src.slice(end);

// 插到 createServer 之前
const anchor = 'const server = createServer(async (req, res) => {';
const at = src.indexOf(anchor);
if (at < 0) { console.error('未找到 createServer'); process.exit(1); }
src = src.slice(0, at) + block.trimEnd() + '\n\n' + src.slice(at);

writeFileSync(P, src, 'utf8');
console.log(JSON.stringify({ moved: block.split('\n').length, from: moveStart, to: at }));