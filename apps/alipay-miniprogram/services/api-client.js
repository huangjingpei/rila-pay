/**
 * 统一支付接口客户端（支付宝小程序）。
 * 只调用 /v1/payments 与 /v1/capabilities；不出现支付宝专属业务路径。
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

function statusToCode(status) {
  if (status === 400) return '10001';
  if (status === 401 || status === 403) return '40001';
  if (status === 429) return '40003';
  return '50001';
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
        my.request({
          url: config.baseUrl + pathWithQuery,
          method,
          timeout: options.timeout || config.timeout.query,
          headers: {
            'Content-Type': 'application/json; charset=utf-8',
            'X-Request-Id': requestId,
            'X-Timestamp': timestamp,
            'X-Nonce': requestNonce,
            'X-Signature': signature,
            'Idempotency-Key': requestId,
            'X-App-Id': config.appId,
          },
          data: method === 'GET' ? undefined : bodyText,
          dataType: 'json',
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
                  { code: statusToCode(res.status), message: '网关响应非 JSON（HTTP ' + res.status + '）' },
                  res.status
                )
              );
              return;
            }
            if (envelope.code !== '0') {
              reject(new ApiError(envelope, res.status));
              return;
            }
            resolve(envelope);
          },
          fail(err) {
            reject(
              new ApiError(
                { code: '50002', message: '网络不可达：' + ((err && err.errorMessage) || 'unknown') },
                0
              )
            );
          },
        });
      })
  );
}

function createPayment(params) {
  return request({
    method: 'POST',
    path: '/v1/payments',
    body: params,
    timeout: config.timeout.create,
  }).then((envelope) => envelope.data.payment);
}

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
