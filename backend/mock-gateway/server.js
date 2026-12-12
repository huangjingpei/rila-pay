#!/usr/bin/env node
/*
 * Rilapay 统一支付网关 —— 可切换的本地 Stub 实现（仅供三端 Demo 联调）
 *
 * 用途：在真实统一支付服务未就绪时，按《02-unified-payment-api-v0.1.md》的契约
 *      返回同结构、同状态枚举、同错误码的响应，让小程序 / App 端内流程可以跑通。
 *
 * 明确不做（避免伪造能力）：
 *   1. 不签名、不验真签、不调用微信/支付宝任何接口；
 *   2. 返回的 prepay_id / paySign / orderStr / tradeNo 均为 STUB_ 前缀占位值，
 *      真机拉起真实收银台必然失败，属预期行为（见 docs/06 的阻塞点 B1）；
 *   3. 资金、对账、退款（P5~P13）未实现。
 *
 * 运行：node mock-gateway/server.js  （默认 http://127.0.0.1:8787 ，无第三方依赖）
 * 环境变量：
 *   PORT                 监听端口，默认 8787
 *   ALLOW_STUB_SIGN      默认 true；设为 false 时只接受真实 RSA 签名（本地无法验签，会全量 40001）
 *   WX_MINI_APPID        小程序 AppID 占位值，用于响应 channelParams.appId
 *   WX_APP_APPID         开放平台移动应用 AppID 占位值
 *   WX_MCHID             商户号占位值
 *   DISABLED_SCENES      逗号分隔，例如 "WECHAT:H5,ALIPAY:NATIVE"，用于验证 P14 能力过滤
 */

'use strict';

const http = require('http');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const { URL } = require('url');

const PORT = Number(process.env.PORT || 8787);
const ALLOW_STUB_SIGN = String(process.env.ALLOW_STUB_SIGN || 'true') !== 'false';
const WX_MINI_APPID = process.env.WX_MINI_APPID || 'wxPLACEHOLDER0000000';
const WX_APP_APPID = process.env.WX_APP_APPID || 'wxPLACEHOLDER0000001';
const WX_MCHID = process.env.WX_MCHID || '1900000000';
const DISABLED_SCENES = new Set(
  String(process.env.DISABLED_SCENES || '')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
);

const CHANNEL_SCENES = {
  WECHAT: ['APP', 'JSAPI', 'MINI_PROGRAM', 'H5', 'NATIVE'],
  ALIPAY: ['APP', 'MINI_PROGRAM', 'JSAPI', 'H5', 'NATIVE'],
};

const SCENE_PRODUCT_NAME = {
  WECHAT: {
    APP: 'APP支付',
    JSAPI: 'JSAPI支付',
    MINI_PROGRAM: '小程序支付',
    H5: 'H5支付',
    NATIVE: 'Native支付',
  },
  ALIPAY: {
    APP: 'APP支付',
    JSAPI: 'JSAPI支付',
    MINI_PROGRAM: '小程序支付',
    H5: '手机网站支付',
    NATIVE: '当面付',
  },
};

/** outTradeNo -> payment record */
const orders = new Map();
/** X-Nonce -> 首次出现时间戳（秒） */
const nonces = new Map();

const MAX_AMOUNT = 100000000; // 单笔上限占位值（分），真实值以渠道配置为准
const DEFAULT_EXPIRE_MS = 15 * 60 * 1000;

function nowIso() {
  // 契约要求响应回显 +08:00
  const d = new Date(Date.now() + 8 * 3600 * 1000);
  return d.toISOString().replace('Z', '+08:00');
}

function uuid() {
  return crypto.randomUUID();
}

function randAlnum(n) {
  const chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789';
  let out = '';
  const bytes = crypto.randomBytes(n);
  for (let i = 0; i < n; i += 1) out += chars[bytes[i] % chars.length];
  return out;
}

function ok(res, requestId, channel, data) {
  return json(res, 200, {
    success: true,
    code: '0',
    message: 'OK',
    requestId,
    traceId: randAlnum(16),
    channel,
    data,
  });
}

function fail(res, requestId, code, message, channel, data, httpStatus) {
  return json(res, httpStatus || 200, {
    success: false,
    code,
    message,
    requestId,
    traceId: randAlnum(16),
    channel,
    data: data || undefined,
  });
}

function json(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': '*',
    'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
  });
  res.end(text);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', (c) => {
      chunks.push(c);
      if (Buffer.concat(chunks).length > 1024 * 1024) reject(new Error('body too large'));
    });
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8');
      resolve(raw);
    });
    req.on('error', reject);
  });
}

/** 契约 1.2 / 1.7：时间窗 → nonce 去重 → 签名（Stub 只认 STUB 占位签名） */
function checkHeaders(req, headers, simulate) {
  if (simulate === '40001') return { code: '40001', message: '无权限' };
  const ts = Number(headers['x-timestamp']);
  if (!ts) return { code: '10001', message: 'missing X-Timestamp' };
  if (Math.abs(Date.now() / 1000 - ts) > 300) return { code: '40001', message: '时间戳超出 300s 窗口' };
  const nonce = headers['x-nonce'];
  if (!nonce) return { code: '10001', message: 'missing X-Nonce' };
  if (nonces.has(nonce)) return { code: '40001', message: 'nonce 重复（疑似重放）' };
  nonces.set(nonce, Date.now());
  if (nonces.size > 5000) {
    const cutoff = Date.now() - 300000;
    for (const [k, v] of nonces) if (v < cutoff) nonces.delete(k);
  }
  const sig = headers['x-signature'];
  if (!sig) return { code: '40001', message: 'missing X-Signature' };
  if (!ALLOW_STUB_SIGN && sig === 'STUB') {
    return { code: '40001', message: 'Stub 签名已禁用（ALLOW_STUB_SIGN=false）' };
  }
  return null;
}

function channelParams(channel, scene, outTradeNo) {
  const timeStamp = String(Math.floor(Date.now() / 1000));
  const nonceStr = randAlnum(32);
  if (channel === 'WECHAT' && (scene === 'MINI_PROGRAM' || scene === 'JSAPI')) {
    return {
      appId: scene === 'MINI_PROGRAM' ? WX_MINI_APPID : WX_MINI_APPID,
      timeStamp,
      nonceStr,
      package: `prepay_id=wxSTUB${outTradeNo}${randAlnum(6)}`,
      signType: 'RSA',
      paySign: `STUB_PAY_SIGN_${randAlnum(24)}`,
    };
  }
  if (channel === 'WECHAT' && scene === 'APP') {
    return {
      appId: WX_APP_APPID,
      partnerId: WX_MCHID,
      prepayId: `wxSTUB${outTradeNo}${randAlnum(6)}`,
      package: 'Sign=WXPay',
      nonceStr,
      timeStamp,
      sign: `STUB_SIGN_${randAlnum(24)}`,
    };
  }
  if (channel === 'WECHAT' && scene === 'H5') {
    return { h5Url: `https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=STUB${outTradeNo}` };
  }
  if (channel === 'WECHAT' && scene === 'NATIVE') {
    return { codeUrl: `weixin://wxpay/bizpayurl?pr=STUB${outTradeNo}` };
  }
  if (channel === 'ALIPAY' && scene === 'APP') {
    return { orderStr: `STUB_ORDER_STR_${outTradeNo}_${randAlnum(16)}` };
  }
  if (channel === 'ALIPAY' && (scene === 'MINI_PROGRAM' || scene === 'JSAPI')) {
    return { tradeNo: `2026121222001STUB${outTradeNo}` };
  }
  if (channel === 'ALIPAY' && scene === 'H5') {
    return { redirectUrl: `https://openapi.alipay.com/gateway.do?method=alipay.trade.wap.pay&stub=${outTradeNo}` };
  }
  if (channel === 'ALIPAY' && scene === 'NATIVE') {
    return { qrCode: `https://qr.alipay.com/STUB${outTradeNo}` };
  }
  return {};
}

function nextAction(channel, scene) {
  if (channel === 'WECHAT' && scene === 'H5') return 'REDIRECT';
  if (channel === 'WECHAT' && scene === 'NATIVE') return 'QRCODE';
  if (channel === 'ALIPAY' && scene === 'H5') return 'WAP_FORM';
  if (channel === 'ALIPAY' && scene === 'NATIVE') return 'QRCODE';
  return 'SDK';
}

function publicPayment(o) {
  const p = {
    outTradeNo: o.outTradeNo,
    channel: o.channel,
    scene: o.scene,
    status: o.status,
    amount: o.amount,
    paidAmount: o.paidAmount,
    refundedAmount: o.refundedAmount,
    expireAt: o.expireAt,
    createdAt: o.createdAt,
    nextAction: o.status === 'PAID' || o.status === 'CLOSED' ? 'NONE' : o.nextAction,
    channelParams: o.channelParams,
  };
  if (o.channelTradeNo) p.channelTradeNo = o.channelTradeNo;
  if (o.paidAt) p.paidAt = o.paidAt;
  return p;
}

function sceneAvailable(channel, scene) {
  if (!CHANNEL_SCENES[channel] || !CHANNEL_SCENES[channel].includes(scene)) return false;
  return !DISABLED_SCENES.has(`${channel}:${scene}`);
}

function validateCreate(body) {
  const { outTradeNo, channel, scene, amount, currency, subject } = body || {};
  if (!outTradeNo || typeof outTradeNo !== 'string' || !/^[A-Za-z0-9]{6,32}$/.test(outTradeNo)) {
    return { code: '10003', message: '订单号重复或非法' };
  }
  if (!channel || !['WECHAT', 'ALIPAY'].includes(channel)) return { code: '10001', message: '渠道非法' };
  if (!scene || !CHANNEL_SCENES[channel].includes(scene)) return { code: '10001', message: '场景非法' };
  if (!Number.isInteger(amount) || amount <= 0) return { code: '10002', message: '金额非法' };
  if (amount > MAX_AMOUNT) return { code: '10002', message: '金额非法' };
  if (currency !== 'CNY') return { code: '10001', message: 'currency 必须为 CNY' };
  if (!subject || typeof subject !== 'string' || subject.length === 0 || subject.length > 127) {
    return { code: '10001', message: 'subject 缺失或超长' };
  }
  if (!sceneAvailable(channel, scene)) return { code: '30004', message: '渠道未开通该产品' };
  // 契约 2.1 将 openId 列为 JSAPI/MINI_PROGRAM 必填；实际仅微信侧需要，
  // 支付宝小程序用 tradeNo 拉起、无 openid 概念。此处按渠道区分，并在 docs/06 标注为待澄清项。
  if (channel === 'WECHAT' && (scene === 'JSAPI' || scene === 'MINI_PROGRAM') && !body.openId) {
    return { code: '30005', message: '用户标识无效（缺 openId）' };
  }
  if (scene === 'H5' && !body.clientIp) return { code: '10001', message: 'scene=H5 时 clientIp 必填' };
  return null;
}

async function handleCreate(req, res, headers, bodyRaw, simulate) {
  const requestId = headers['x-request-id'] || uuid();
  let body;
  try {
    body = JSON.parse(bodyRaw || '{}');
  } catch (e) {
    return fail(res, requestId, '10001', '请求体不是合法 JSON', undefined, undefined, 400);
  }
  const err = validateCreate(body);
  if (err) return fail(res, requestId, err.code, err.message, body.channel);

  const exist = orders.get(body.outTradeNo);
  if (exist) {
    // 契约 2.1：同 outTradeNo 24h 内重复调用返回首次结果，不重复下单
    return ok(res, requestId, exist.channel, { payment: publicPayment(exist) });
  }

  const expireAt = body.expireAt || new Date(Date.now() + DEFAULT_EXPIRE_MS + 8 * 3600 * 1000)
    .toISOString()
    .replace('Z', '+08:00');
  const record = {
    outTradeNo: body.outTradeNo,
    channel: body.channel,
    scene: body.scene,
    status: 'PAYING',
    amount: body.amount,
    paidAmount: 0,
    refundedAmount: 0,
    expireAt,
    createdAt: nowIso(),
    nextAction: nextAction(body.channel, body.scene),
    channelParams: channelParams(body.channel, body.scene, body.outTradeNo),
    attach: body.attach,
    idempotencyKey: headers['idempotency-key'] || '',
  };
  orders.set(record.outTradeNo, record);
  log(`P1 create ${record.outTradeNo} ${record.channel}/${record.scene} amount=${record.amount} requestId=${requestId}`);
  return ok(res, requestId, record.channel, { payment: publicPayment(record) });
}

function log(msg) {
  const t = new Date().toISOString();
  console.log(`[${t}] ${msg}`);
}

function capabilities(query) {
  const updatedAt = nowIso();
  const channels = Object.keys(CHANNEL_SCENES)
    .filter((c) => !query.channel || c === query.channel)
    .map((channel) => {
      const scenes = CHANNEL_SCENES[channel]
        .filter((s) => !query.scene || s === query.scene)
        .map((scene) => {
          const available = sceneAvailable(channel, scene);
          const required = [];
          if (channel === 'WECHAT' && (scene === 'JSAPI' || scene === 'MINI_PROGRAM')) required.push('openId', 'appId');
          if (scene === 'H5') required.push('clientIp');
          return {
            scene,
            available,
            productName: SCENE_PRODUCT_NAME[channel][scene],
            limits: { minAmount: 1, maxAmount: MAX_AMOUNT },
            requiredFields: required,
            reasonCode: available ? undefined : '30004',
            reasonMessage: available ? undefined : '渠道未开通该产品（Stub 由 DISABLED_SCENES 模拟）',
            supportsPartialRefund: true,
          };
        });
      return {
        channel,
        available: scenes.some((s) => s.available),
        scenes,
      };
    });
  return { channels, updatedAt };
}

async function route(req, res, url) {
  const method = req.method || 'GET';
  const pathname = url.pathname;
  const headers = req.headers;
  const simulate = headers['x-dev-simulate'] || url.searchParams.get('simulate') || '';
  const latency = Number(headers['x-dev-latency-ms'] || 0);

  if (method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Headers': '*',
      'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
    });
    return res.end();
  }

  if (method === 'GET' && (pathname === '/' || pathname === '/index.html')) {
    const file = path.join(__dirname, 'dev-console.html');
    const html = fs.readFileSync(file);
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    return res.end(html);
  }

  const bodyRaw = method === 'POST' ? await readBody(req) : '';
  if (latency > 0) await new Promise((r) => setTimeout(r, latency));

  if (simulate === '30003') {
    return fail(res, headers['x-request-id'] || uuid(), '30003', '渠道超时，结果未知', undefined);
  }
  if (simulate === '30004') {
    return fail(res, headers['x-request-id'] || uuid(), '30004', '渠道未开通该产品', undefined);
  }
  if (simulate === '40003') {
    res.setHeader('Retry-After', '1');
    return fail(res, headers['x-request-id'] || uuid(), '40003', '请求过于频繁', undefined, 429);
  }

  // ---- 开发辅助接口（不属于契约，仅 Stub 提供） ----
  if (pathname.startsWith('/v1/dev/')) {
    return devRoutes(res, method, pathname, bodyRaw);
  }

  const hdrErr = checkHeaders(req, headers, simulate);
  if (hdrErr) {
    return fail(res, headers['x-request-id'] || uuid(), hdrErr.code, hdrErr.message, undefined, undefined, 400);
  }

  if (pathname === '/v1/capabilities' && method === 'GET') {
    return ok(res, headers['x-request-id'] || uuid(), undefined, capabilities({
      channel: url.searchParams.get('channel') || undefined,
      scene: url.searchParams.get('scene') || undefined,
    }));
  }

  if (pathname === '/v1/payments' && method === 'POST') {
    return handleCreate(req, res, headers, bodyRaw, simulate);
  }

  let m = pathname.match(/^\/v1\/payments\/([A-Za-z0-9]{6,32})$/);
  if (m && method === 'GET') {
    const requestId = headers['x-request-id'] || uuid();
    const o = orders.get(m[1]);
    if (!o) return fail(res, requestId, '20001', '订单不存在');
    if (simulate === '50002') return fail(res, requestId, '50002', '依赖不可用');
    o.lastQueriedAt = nowIso();
    return ok(res, requestId, o.channel, {
      payment: publicPayment(o),
      stale: false,
      queriedAt: o.lastQueriedAt,
    });
  }

  m = pathname.match(/^\/v1\/payments\/([A-Za-z0-9]{6,32})\/close$/);
  if (m && method === 'POST') {
    const requestId = headers['x-request-id'] || uuid();
    const o = orders.get(m[1]);
    if (!o) return fail(res, requestId, '20001', '订单不存在');
    if (o.status === 'PAID') return fail(res, requestId, '20002', '当前状态不允许该操作', o.channel);
    let closed = false;
    if (o.status !== 'CLOSED') {
      o.status = 'CLOSED';
      closed = true;
      log(`P3 close ${o.outTradeNo} requestId=${requestId}`);
    }
    return ok(res, requestId, o.channel, { closed, payment: publicPayment(o) });
  }

  m = pathname.match(/^\/v1\/payments\/([A-Za-z0-9]{6,32})\/sync$/);
  if (m && method === 'POST') {
    const requestId = headers['x-request-id'] || uuid();
    const o = orders.get(m[1]);
    if (!o) return fail(res, requestId, '20001', '订单不存在');
    return ok(res, requestId, o.channel, {
      payment: publicPayment(o),
      changed: false,
      previousStatus: o.status,
      syncSource: 'CHANNEL_QUERY',
    });
  }

  return fail(res, headers['x-request-id'] || uuid(), '10001', '接口不存在（Stub 仅实现 P1/P2/P3/P4/P14）', undefined, undefined, 400);
}

function devRoutes(res, method, pathname, bodyRaw) {
  let m = pathname.match(/^\/v1\/dev\/payments\/([A-Za-z0-9]{6,32})\/settle$/);
  if (m && method === 'POST') {
    const o = orders.get(m[1]);
    if (!o) return json(res, 200, { success: false, message: 'order not found' });
    let body = {};
    try {
      body = JSON.parse(bodyRaw || '{}');
    } catch (e) {}
    const status = body.status === 'CLOSED' ? 'CLOSED' : 'PAID';
    o.status = status;
    if (status === 'PAID') {
      o.paidAmount = o.amount;
      o.paidAt = nowIso();
      o.channelTradeNo = `STUB${o.channel}${Date.now()}`;
    }
    log(`DEV settle ${o.outTradeNo} -> ${status}`);
    return json(res, 200, { success: true, payment: publicPayment(o) });
  }
  if (pathname === '/v1/dev/payments' && method === 'GET') {
    return json(res, 200, {
      success: true,
      list: Array.from(orders.values()).reverse().map(publicPayment),
    });
  }
  if (pathname === '/v1/dev/reset' && method === 'POST') {
    orders.clear();
    return json(res, 200, { success: true });
  }
  return json(res, 404, { success: false, message: 'unknown dev route' });
}

const server = http.createServer((req, res) => {
  let url;
  try {
    url = new URL(req.url, `http://${req.headers.host || '127.0.0.1'}`);
  } catch (e) {
    res.writeHead(400);
    return res.end('bad request');
  }
  route(req, res, url).catch((e) => {
    log(`ERROR ${e && e.stack ? e.stack : e}`);
    if (!res.headersSent) fail(res, uuid(), '50001', '系统内部错误');
  });
});

server.listen(PORT, '0.0.0.0', () => {
  log(`Rilapay Stub Gateway listening on http://127.0.0.1:${PORT}`);
  log(`dev console: http://127.0.0.1:${PORT}/`);
  log(`ALLOW_STUB_SIGN=${ALLOW_STUB_SIGN} DISABLED_SCENES=${Array.from(DISABLED_SCENES).join(',') || '-'}`);
});
