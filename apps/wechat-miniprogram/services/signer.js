/**
 * 请求签名适配器。
 * - stub：固定占位签名，鉴权由本地 Stub 网关放行（严禁用于生产）
 * - signService：把待签内容交给商户自建签名服务代签（私钥不下发到客户端）
 *
 * 契约 1.7 的待签串由服务端拼装：
 *   METHOD + "\n" + PATH_WITH_QUERY + "\n" + X-Timestamp + "\n" + X-Nonce + "\n" + SHA256(body).hex
 * 客户端只上传原始要素，避免在小程序内实现 RSA 与 SHA256，也避免私钥进包。
 */

const config = require('../config/index');

function stubSign() {
  return Promise.resolve('STUB');
}

function signViaService(payload) {
  if (!config.signServiceUrl) {
    return Promise.reject(
      new Error('signServiceUrl 未配置：生产环境必须提供代签服务，详见 docs/06 阻塞点 B3')
    );
  }
  return new Promise((resolve, reject) => {
    wx.request({
      url: config.signServiceUrl,
      method: 'POST',
      timeout: config.timeout.create,
      header: { 'Content-Type': 'application/json' },
      data: payload,
      success(res) {
        const data = res.data || {};
        if (res.statusCode === 200 && data.signature) {
          resolve(data.signature);
        } else {
          reject(new Error('签名服务返回异常：HTTP ' + res.statusCode));
        }
      },
      fail(err) {
        reject(new Error('签名服务不可达：' + (err.errMsg || 'unknown')));
      },
    });
  });
}

function sign(method, pathWithQuery, timestamp, nonce, bodyText) {
  if (config.signMode === 'stub') return stubSign();
  return signViaService({
    method,
    pathWithQuery,
    timestamp,
    nonce,
    body: bodyText,
  });
}

module.exports = { sign };
