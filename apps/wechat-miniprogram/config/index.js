/**
 * 端侧唯一配置入口：切换 stub / 生产只需改 env 与 baseUrl。
 *
 * 重要：
 * 1) 小程序包内不得存放任何渠道私钥 / APIv3 密钥 / 商户号密钥（01 §2.10）。
 * 2) 契约 1.7 的 X-Signature 是「调用方私钥签名」，客户端无法安全持有私钥，
 *    因此这里提供 signMode='signService'：由商户自建签名服务（BFF）代签，
 *    客户端只透传 method/path/timestamp/nonce/body。该服务的落地是阻塞点 B3（见 docs/06）。
 * 3) Stub 模式下签名固定为 'STUB'，仅用于本地联调网关。
 */

const ENV = 'stub'; // 'stub' | 'prod'

const PRESETS = {
  stub: {
    baseUrl: 'http://127.0.0.1:8787/v1', // 真机调试需换成电脑局域网 IP 或内网穿透域名
    signMode: 'stub',
    signServiceUrl: '',
  },
  prod: {
    baseUrl: 'https://pay.example.com/v1', // 占位：替换为真实统一支付服务域名（必须 HTTPS）
    signMode: 'signService',
    signServiceUrl: 'https://pay.example.com/v1/auth/sign', // 占位：商户侧签名服务
  },
};

module.exports = Object.assign(
  {
    env: ENV,
    // 支付渠道与场景：两者都是统一接口的枚举入参，不是独立业务路径
    channel: 'WECHAT',
    scene: 'MINI_PROGRAM', // 小程序内支付 = JSAPI 支付的小程序场景
    // AppID 占位：真实值为已认证小程序 AppID，且必须与商户号完成绑定（docs/03 表 A）
    appId: 'wxPLACEHOLDER0000000',
    // 演示用 openId 占位：真实链路需 wx.login → 服务端 code2Session 换取
    openId: 'oSTUB_OPENID_DEMO_0001',
    // 每次请求的超时（契约 2.0：P1 3s / P2 2s / P14 1s）
    timeout: { create: 3000, query: 2000, close: 3000, capability: 1000 },
    // 结果页轮询参数（契约 2.2：单订单 2 QPS，建议 2s 一次）
    pollIntervalMs: 2000,
    pollMaxTimes: 45,
  },
  PRESETS[ENV]
);
