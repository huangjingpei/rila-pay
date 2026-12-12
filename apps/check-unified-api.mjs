#!/usr/bin/env node
/**
 * 约束自检：三端客户端只能调用统一支付接口，不得出现渠道专属业务路径。
 * 规则来源：01 §2.5.1「单一入口」、§2.5.8（渠道差异只允许在适配层）。
 *
 * 用法：node apps/check-unified-api.mjs
 * 退出码 0 = 通过；1 = 发现违规。
 */

import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';

const root = path.dirname(fileURLToPath(import.meta.url));

const FORBIDDEN = [
  { pattern: /\/wechat\//i, reason: '出现微信专属业务路径 /wechat/' },
  { pattern: /\/alipay\//i, reason: '出现支付宝专属业务路径 /alipay/' },
  { pattern: /pay\/transactions/i, reason: '出现微信支付渠道接口 /v3/pay/transactions' },
  { pattern: /alipay\.trade\./i, reason: '出现支付宝渠道接口名 alipay.trade.*' },
  { pattern: /api\.mch\.weixin\.qq\.com/i, reason: '出现微信商户直连域名' },
  { pattern: /openapi\.alipay\.com/i, reason: '出现支付宝网关直连域名' },
  { pattern: /\bmchid\b/i, reason: '出现微信商户号参数（应只在服务端适配层）' },
];

const REQUIRED_IN_CLIENT = '/v1/payments';

const ALLOWED_EXT = new Set(['.js', '.mjs', '.kt', '.java', '.wxml', '.axml', '.ts', '.json']);

function walk(dir, files = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === 'node_modules' || entry.name.startsWith('.')) continue;
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) walk(full, files);
    else if (ALLOWED_EXT.has(path.extname(entry.name))) files.push(full);
  }
  return files;
}

const files = walk(root).filter((f) => !f.endsWith('check-unified-api.mjs'));
const violations = [];
let hasClient = false;

for (const file of files) {
  const rel = path.relative(root, file).split(path.sep).join('/');
  const raw = fs.readFileSync(file, 'utf8');
  // 注释里会出现「不得出现 /wechat/**」这类说明，扫描前剔除注释，避免误报
  const text = raw
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/<!--[\s\S]*?-->/g, '')
    .split('\n')
    .filter((line) => !/^\s*(\/\/|\*|--)/.test(line))
    .join('\n');
  for (const rule of FORBIDDEN) {
    if (rule.pattern.test(text)) {
      violations.push(`${rel}: ${rule.reason}`);
    }
  }
  if (/api-client\.(js|kt)$/.test(rel) || rel.endsWith('UnifiedPayClient.kt')) {
    hasClient = true;
    if (!raw.includes(REQUIRED_IN_CLIENT)) {
      violations.push(`${rel}: 客户端未调用统一接口 ${REQUIRED_IN_CLIENT}`);
    }
  }
}

if (!hasClient) violations.push('未找到统一接口客户端实现（api-client.js / UnifiedPayClient.kt）');

if (violations.length === 0) {
  console.log(`PASS  扫描 ${files.length} 个客户端文件，未发现渠道专属业务路径。`);
  process.exit(0);
}

console.log('FAIL  发现以下问题：');
for (const v of violations) console.log(' - ' + v);
process.exit(1);
