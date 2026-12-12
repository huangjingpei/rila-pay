/**
 * 统一错误码文案（来自《01-payment-requirements-v0.1.md》§2.5.6，禁止自定义新码）。
 * 逻辑判断只用 code，message 仅用于展示。
 */
const CODES = {
  '0': { text: '成功', retryable: false, hint: '' },
  '10001': { text: '参数缺失或非法', retryable: false, hint: '检查请求字段与 scene 取值' },
  '10002': { text: '金额非法', retryable: false, hint: '金额为整数分，且不超过渠道单笔上限' },
  '10003': { text: '订单号重复或非法', retryable: false, hint: 'outTradeNo 需 6~32 位字母数字且全局唯一' },
  '10004': { text: '场景与端不匹配', retryable: false, hint: '小程序内不能调用 App/H5 场景' },
  '20001': { text: '订单不存在', retryable: false, hint: '核对 outTradeNo' },
  '20002': { text: '当前状态不允许该操作', retryable: false, hint: '以查询结果为准' },
  '20003': { text: '订单已关闭', retryable: false, hint: '引导用户重新下单' },
  '20004': { text: '订单已支付', retryable: false, hint: '直接跳成功页' },
  '20005': { text: '金额与订单不符', retryable: false, hint: '需人工核查，属于高危差异' },
  '20006': { text: '退款金额超限', retryable: false, hint: '累计退款不得超过实收' },
  '20007': { text: '订单已过期', retryable: false, hint: '重新下单' },
  '30001': { text: '渠道返回失败', retryable: false, hint: '查看 channelCode，引导更换支付方式' },
  '30002': { text: '渠道签名/证书错误', retryable: false, hint: '服务端密钥问题，需立即告警' },
  '30003': { text: '渠道超时，结果未知', retryable: true, hint: '不要重复下单，先查询支付结果' },
  '30004': { text: '渠道未开通该产品', retryable: false, hint: '走资质申请流程，收银台应隐藏该方式' },
  '30005': { text: '用户标识无效', retryable: false, hint: 'openId 缺失或不属于该 AppID，需重新授权' },
  '40001': { text: '无权限', retryable: false, hint: '检查调用凭证与签名' },
  '40002': { text: '触发风控/限额', retryable: false, hint: '引导其他支付方式' },
  '40003': { text: '请求过于频繁', retryable: true, hint: '按 Retry-After 退避后重试' },
  '50001': { text: '系统内部错误', retryable: true, hint: '幂等前提下可重试' },
  '50002': { text: '依赖不可用', retryable: true, hint: '退避重试或降级' },
  '50003': { text: '请求处理中', retryable: true, hint: '稍后查询，不要重复提交写请求' },
  '60001': { text: '对账文件缺失', retryable: true, hint: '延后重跑' },
  '60002': { text: '对账任务失败', retryable: true, hint: '告警并重跑' },
};

function describe(code) {
  return CODES[code] || { text: '未知错误（' + code + '）', retryable: false, hint: '按 traceId 排查服务端日志' };
}

module.exports = { describe, CODES };
