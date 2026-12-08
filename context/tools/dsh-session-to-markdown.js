// dsh-session-to-markdown.js — DSH 会话事件流还原为对话 Markdown
// 用法： node dsh-session-to-markdown.js <session.jsonl> <out.md> [--tools]
//   不带 --tools： 只保留用户/助手正文，剥掉 system-reminder 等注入块
//   带 --tools：   追加工具调用与结果（截断摘要）
const fs = require('fs');

const inPath = process.argv[2];
const outPath = process.argv[3];
const withTools = process.argv.includes('--tools');
if (!inPath || !outPath) {
  console.error('usage: node dsh-session-to-markdown.js <session.jsonl> <out.md> [--tools]');
  process.exit(2);
}
const lines = fs.readFileSync(inPath, 'utf8').split('\n').filter(Boolean);

const partsOf = (content) => {
  if (!content) return { text: '', tools: [] };
  const arr = Array.isArray(content) ? content : [content];
  let text = '';
  const tools = [];
  for (const p of arr) {
    if (!p || typeof p !== 'object') continue;
    if (p.type === 'text') text += p.text || '';
    else if (p.type === 'tool-call') tools.push(p.name);
  }
  return { text, tools };
};

const scrub = (s) => s
  .replace(/<system-reminder>[\s\S]*?<\/system-reminder>/g, '')
  .replace(/Time sampled while preparing[\s\S]*?Elapsed since the preceding [\s\S]*?unavailable\./g, '')
  .replace(/^Browser time zone for this request.*$/gm, '')
  .replace(/The user changed the approval policy[\s\S]*?approval"?\./g, '')
  .replace(/\n{3,}/g, '\n\n')
  .trim();

const out = [];
let turn = 0;
for (const line of lines) {
  let e;
  try { e = JSON.parse(line); } catch { continue; }
  const d = e.data || {};
  if (e.type === 'session') {
    out.push(`# DSH 会话\n\n- 会话 id：\`${e.id}\`\n- 创建时间：${new Date(e.createdAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' })}\n- 工作目录：\`${e.cwd}\`\n`);
    continue;
  }
  if (e.type === 'turn/start') { turn = d.turn ?? turn + 1; out.push(`\n---\n\n## 第 ${turn} 轮`); continue; }
  if (e.type === 'user/message') {
    const { text } = partsOf(d.content ?? d.message?.content);
    const t = scrub(text || '');
    if (t) out.push(`\n**用户：**\n\n${t}\n`);
    continue;
  }
  if (e.type === 'assistant/message') {
    const { text, tools } = partsOf(d.message?.content ?? d.content);
    const t = text.trim();
    if (t) out.push(`\n**助手：**\n\n${t}\n`);
    if (withTools && tools.length) out.push(`\n> 工具：${[...new Set(tools)].join(', ')}\n`);
    continue;
  }
  if (withTools && e.type === 'tool/call') {
    let a = d.arguments ?? '';
    try { a = JSON.parse(a); } catch {}
    const s = typeof a === 'string' ? a : JSON.stringify(a);
    out.push(`\n<details><summary>${d.name}</summary>\n\n\`\`\`\n${s.slice(0, 900)}\n\`\`\`\n</details>`);
    continue;
  }
  if (withTools && e.type === 'tool/result') {
    const { text } = partsOf(d.message?.content ?? d.content);
    if (!text.trim()) continue;
    out.push(`\n<details><summary>结果</summary>\n\n\`\`\`\n${text.slice(0, 900)}\n\`\`\`\n</details>`);
    continue;
  }
}
fs.writeFileSync(outPath, out.join('\n'), 'utf8');
console.log(JSON.stringify({ out: outPath, bytes: fs.statSync(outPath).size }));