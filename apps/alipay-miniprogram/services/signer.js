/**
 * 请求签名适配器（支付宝小程序）。
 * stub：占位签名，仅本地 Stub 网关放行；signService：由商户签名服务代签。
 */

const config = require('../config/index');

function sign(method, pathWithQuery, timestamp, nonce, bodyText) {
  if (config.signMode === 'stub') return Promise.resolve('STUB');

  if (!config.signServiceUrl) {
    return Promise.reject(new Error('signServiceUrl 未配置：生产必须提供代签服务（docs/06 阻塞点 B3）'));
  }

  return new Promise((resolve, reject) => {
    my.request({
      url: config.signServiceUrl,
      method: 'POST',
      timeout: config.timeout.create,
      headers: { 'Content-Type': 'application/json' },
      data: { method, pathWithQuery, timestamp, nonce, body: bodyText },
      success(res) {
        const data = res.data || {};
        if (res.status === 200 && data.signature) resolve(data.signature);
        else reject(new Error('签名服务返回异常：HTTP ' + res.status));
      },
      fail(err) {
        reject(new Error('签名服务不可达：' + ((err && err.errorMessage) || 'unknown')));
      },
    });
  });
}

module.exports = { sign };
