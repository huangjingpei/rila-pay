/**
 * 统一错误码文案（01 §2.5.6）。逻辑判断只用 code。
 */
const CODES = {
  '0': { text: '成功', retryable: false },
  '10001': { text: '参数缺失或非法', retryable: false },
  '10002': { text: '金额非法', retryable: false },
  '10003': { text: '订单号重复或非法', retryable: false },
  '10004': { text: '场景与端不匹配', retryable: false },
  '20001': { text: '订单不存在', retryable: false },
  '20002': { text: '当前状态不允许该操作', retryable: false },
  '20003': { text: '订单已关闭', retryable: false },
  '20004': { text: '订单已支付', retryable: false },
  '20005': { text: '金额与订单不符', retryable: false },
  '20006': { text: '退款金额超限', retryable: false },
  '20007': { text: '订单已过期', retryable: false },
  '30001': { text: '渠道返回失败', retryable: false },
  '30002': { text: '渠道签名/证书错误', retryable: false },
  '30003': { text: '渠道超时，结果未知', retryable: true },
  '30004': { text: '渠道未开通该产品', retryable: false },
  '30005': { text: '用户标识无效', retryable: false },
  '40001': { text: '无权限', retryable: false },
  '40002': { text: '触发风控/限额', retryable: false },
  '40003': { text: '请求过于频繁', retryable: true },
  '50001': { text: '系统内部错误', retryable: true },
  '50002': { text: '依赖不可用', retryable: true },
  '50003': { text: '请求处理中', retryable: true },
  '60001': { text: '对账文件缺失', retryable: true },
  '60002': { text: '对账任务失败', retryable: true },
};

function describe(code) {
  return CODES[code] || { text: '未知错误（' + code + '）', retryable: false };
}

module.exports = { describe, CODES };
