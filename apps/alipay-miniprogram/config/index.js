/**
 * 端侧唯一配置入口（支付宝小程序）。切换 stub / 生产只改 env。
 *
 * 支付宝小程序不向端侧下发 appId 之外的能力：tradeNo 由统一支付服务在下单响应
 * 的 channelParams 中返回，小程序只负责 my.tradePay 拉起。
 * 同样不存在支付宝专属业务路径，全部走 /v1/payments。
 */

const ENV = 'stub'; // 'stub' | 'prod'

const PRESETS = {
  stub: {
    baseUrl: 'http://127.0.0.1:8787/v1', // 真机需改为可访问的地址（Alipay 小程序工具要求 HTTPS 或已加白名单）
    signMode: 'stub',
    signServiceUrl: '',
  },
  prod: {
    baseUrl: 'https://pay.example.com/v1', // 占位
    signMode: 'signService',
    signServiceUrl: 'https://pay.example.com/v1/auth/sign', // 占位：商户签名服务
  },
};

module.exports = Object.assign(
  {
    env: ENV,
    channel: 'ALIPAY',
    scene: 'MINI_PROGRAM',
    // 支付宝小程序 AppID（2021 开头），仅用于日志与请求头标来源；渠道侧识别由服务端完成
    appId: '2021PLACEHOLDER0000',
    timeout: { create: 3000, query: 2000, close: 3000, capability: 1000 },
    pollIntervalMs: 2000,
    pollMaxTimes: 45,
  },
  PRESETS[ENV]
);
