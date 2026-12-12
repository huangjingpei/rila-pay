#!/usr/bin/env node
/**
 * Kotlin 注释配对静态检查（Kotlin 的块注释可嵌套，`/*` 出现在注释正文里会导致 Unclosed comment）。
 * 用法：node apps/android/scripts/check-kotlin-comments.mjs
 */

import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const targets = [];

function walk(dir) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === 'build' || entry.name.startsWith('.')) continue;
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) walk(full);
    else if (entry.name.endsWith('.kt')) targets.push(full);
  }
}
walk(root);

let failed = 0;

for (const file of targets) {
  const text = fs.readFileSync(file, 'utf8');
  let depth = 0;
  let line = 1;
  let openLine = 0;
  let inString = false;
  const problems = [];

  for (let i = 0; i < text.length; i += 1) {
    const c = text[i];
    const next = text[i + 1];
    if (c === '\n') line += 1;

    if (depth > 0) {
      if (c === '/' && next === '*') {
        depth += 1;
        i += 1;
      } else if (c === '*' && next === '/') {
        depth -= 1;
        i += 1;
        if (depth === 0) openLine = 0;
      }
      continue;
    }

    // 粗粒度字符串处理：跳过 "..." 与 '...' 里的注释符，避免误判
    if (c === '"' || c === "'") {
      const quote = c;
      i += 1;
      while (i < text.length) {
        if (text[i] === '\\') {
          i += 2;
          continue;
        }
        if (text[i] === quote) break;
        if (text[i] === '\n') line += 1;
        i += 1;
      }
      continue;
    }

    if (c === '/' && next === '*') {
      depth = 1;
      openLine = line;
      i += 1;
    }
  }

  if (depth !== 0) {
    problems.push(`未闭合注释（从第 ${openLine} 行开始，嵌套深度 ${depth}）`);
  }
  if (problems.length) {
    failed += 1;
    console.log(`FAIL  ${path.relative(root, file).split(path.sep).join('/')}: ${problems.join('; ')}`);
  } else {
    console.log(`PASS  ${path.relative(root, file).split(path.sep).join('/')}`);
  }
}

console.log(`\n共检查 ${targets.length} 个 .kt 文件，失败 ${failed} 个。`);
process.exit(failed === 0 ? 0 : 1);
