/**
 * 统一支付接口客户端（微信小程序）。
 * 只允许调用统一接口：/v1/payments、/v1/capabilities；不得出现渠道专属路径。
 */

const config = require('../config/index');
const { sign } = require('./signer');
const { describe } = require('../utils/error-map');

class ApiError extends Error {
  constructor(envelope, httpStatus) {
    super((envelope && envelope.message) || '请求失败');
    this.name = 'ApiError';
    this.code = (envelope && envelope.code) || '50001';
    this.httpStatus = httpStatus || 0;
    this.requestId = (envelope && envelope.requestId) || '';
    this.traceId = (envelope && envelope.traceId) || '';
    const data = (envelope && envelope.data) || {};
    this.channelCode = data.channelCode || '';
    this.channelMessage = data.channelMessage || '';
    this.retryable = describe(this.code).retryable;
  }

  displayText() {
    const meta = describe(this.code);
    const extra = this.channelCode ? ' · channelCode=' + this.channelCode : '';
    return meta.text + '（' + this.code + '）' + extra;
  }
}

function nonce() {
  const chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789';
  let out = '';
  for (let i = 0; i < 32; i += 1) out += chars.charAt(Math.floor(Math.random() * chars.length));
  return out;
}

function uuid() {
  // 小程序无 crypto.randomUUID，这里生成符合 UUID(36) 形态的随机串
  const hex = '0123456789abcdef';
  let out = '';
  for (let i = 0; i < 36; i += 1) {
    if (i === 8 || i === 13 || i === 18 || i === 23) out += '-';
    else if (i === 14) out += '4';
    else out += hex.charAt(Math.floor(Math.random() * 16));
  }
  return out;
}

function buildQuery(query) {
  if (!query) return '';
  return Object.keys(query)
    .map((k) => k + '=' + encodeURIComponent(query[k]))
    .join('&');
}

function request(options) {
  const method = options.method || 'GET';
  const queryString = buildQuery(options.query);
  const pathWithQuery = queryString ? options.path + '?' + queryString : options.path;
  const bodyText = method === 'GET' ? '' : JSON.stringify(options.body || {});
  const requestId = uuid();
  const timestamp = String(Math.floor(Date.now() / 1000));
  const requestNonce = nonce();

  return sign(method, pathWithQuery, timestamp, requestNonce, bodyText).then(
    (signature) =>
      new Promise((resolve, reject) => {
        wx.request({
          url: config.baseUrl + pathWithQuery,
          method,
          timeout: options.timeout || config.timeout.query,
          header: {
            'Content-Type': 'application/json; charset=utf-8',
            'X-Request-Id': requestId,
            'X-Timestamp': timestamp,
            'X-Nonce': requestNonce,
            'X-Signature': signature,
            'Idempotency-Key': requestId,
            'X-App-Id': config.appId,
          },
          data: method === 'GET' ? undefined : bodyText,
          success(res) {
            let envelope = res.data;
            if (typeof envelope === 'string') {
              try {
                envelope = JSON.parse(envelope);
              } catch (e) {
                envelope = null;
              }
            }
            if (!envelope || typeof envelope.code === 'undefined') {
              reject(
                new ApiError(
                  { code: statusToCode(res.statusCode), message: '网关响应非 JSON（HTTP ' + res.statusCode + '）' },
                  res.statusCode
                )
              );
              return;
            }
            if (envelope.code !== '0') {
              reject(new ApiError(envelope, res.statusCode));
              return;
            }
            resolve(envelope);
          },
          fail(err) {
            reject(
              new ApiError(
                { code: '50002', message: '网络不可达：' + (err.errMsg || 'unknown') },
                0
              )
            );
          },
        });
      })
  );
}

function statusToCode(statusCode) {
  if (statusCode === 400) return '10001';
  if (statusCode === 401 || statusCode === 403) return '40001';
  if (statusCode === 429) return '40003';
  return '50001';
}

/** P1 创建支付 */
function createPayment(params) {
  return request({
    method: 'POST',
    path: '/v1/payments',
    body: params,
    timeout: config.timeout.create,
  }).then((envelope) => envelope.data.payment);
}

/** P2 查询支付（refresh=true 时强制向渠道查询） */
function queryPayment(outTradeNo, refresh) {
  return request({
    method: 'GET',
    path: '/v1/payments/' + outTradeNo,
    query: refresh ? { refresh: 'true' } : null,
    timeout: config.timeout.query,
  }).then((envelope) => ({
    payment: envelope.data.payment,
    stale: !!envelope.data.stale,
    queriedAt: envelope.data.queriedAt || '',
  }));
}

/** P3 关单 */
function closePayment(outTradeNo, reason) {
  return request({
    method: 'POST',
    path: '/v1/payments/' + outTradeNo + '/close',
    body: { reason: reason || 'USER_CANCEL' },
    timeout: config.timeout.close,
  }).then((envelope) => ({
    payment: envelope.data.payment,
    closed: !!envelope.data.closed,
  }));
}

/** P14 能力查询（决定收银台展示哪些支付方式，避免死按钮） */
function getCapabilities(query) {
  return request({
    method: 'GET',
    path: '/v1/capabilities',
    query: query || null,
    timeout: config.timeout.capability,
  }).then((envelope) => envelope.data);
}

module.exports = {
  ApiError,
  createPayment,
  queryPayment,
  closePayment,
  getCapabilities,
  describe,
};
