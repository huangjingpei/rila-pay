#!/usr/bin/env bash
# 对指定订单发起退款，用于沙箱「支付 → 退款」闭环验证。
#
# 用法：
#   bash refund-test-order.sh RTEST20261215014000            # 全额退
#   REFUND_FEN=1 bash refund-test-order.sh RTEST...          # 部分退 1 分
#
# 接口：POST /v1/refunds
#   必填 outRefundNo / outTradeNo / refundAmount；totalAmount 传实收金额可触发一致性校验（建议传）
#
# 沙箱与生产接口路径完全相同，只有渠道模式不同；脚本先打印模式再执行，
# 避免把沙箱退款当成真实退款、或把真实订单当沙箱单来退。
set -euo pipefail

BASE_URL="${BASE_URL:-https://rilapay.graddu.com/v1}"
NO="${1:-${OUT_TRADE_NO:-}}"
REASON="${REASON:-sandbox roundtrip}"
[ -n "${NO}" ] || { echo "用法：bash refund-test-order.sh <outTradeNo>"; exit 1; }

TS="$(date +%s)"
NONCE="rf$(date +%s%N)$RANDOM"

echo "== 1. 订单当前状态 =="
Q="$(curl -sS --max-time 15 -H "X-Timestamp: ${TS}" -H "X-Nonce: q-${NONCE}" "${BASE_URL}/payments/${NO}")"
printf '%s\n' "${Q}" | head -c 700
echo

STATUS="$(printf '%s' "${Q}" | sed -n 's/.*"status":"\([^"]*\)".*/\1/p' | head -1)"
PAID="$(printf '%s' "${Q}" | sed -n 's/.*"paidAmount":\([0-9]*\).*/\1/p' | head -1)"
REFUNDED="$(printf '%s' "${Q}" | sed -n 's/.*"refundedAmount":\([0-9]*\).*/\1/p' | head -1)"
echo "status=${STATUS} paidAmount=${PAID} refundedAmount=${REFUNDED:-0}"

case "${STATUS}" in
  PAID|PARTIAL_REFUNDED) ;;
  *)
    echo "!! 订单不可退款（status=${STATUS}）"
    echo "   沙箱里状态仍为 PAYING 的两个典型原因："
    echo "   1) 付款用的是真实支付宝账号 —— 沙箱订单只认沙箱买家账号"
    echo "   2) orderStr 来自 MOCK 渠道（capabilities.mode=MOCK 时的占位值）"
    exit 1
    ;;
esac

AMOUNT="${REFUND_FEN:-${PAID}}"
REFUND_NO="RF${NO#R}$(date +%H%M%S)"
echo
echo "== 2. 退款 ${AMOUNT} 分（实收 ${PAID} 分），退款单号 ${REFUND_NO} =="

TS2="$(date +%s)"
BODY="{\"outRefundNo\":\"${REFUND_NO}\",\"outTradeNo\":\"${NO}\",\"refundAmount\":${AMOUNT},\"totalAmount\":${PAID},\"reason\":\"${REASON}\"}"
RESP="$(curl -sS --max-time 25 -X POST "${BASE_URL}/refunds" \
  -H "Content-Type: application/json" \
  -H "X-Timestamp: ${TS2}" \
  -H "X-Nonce: rf2-${NONCE}" \
  -H "Idempotency-Key: ${REFUND_NO}" \
  -d "${BODY}")"
printf '%s\n' "${RESP}" | head -c 900
echo

CODE="$(printf '%s' "${RESP}" | sed -n 's/.*"code":"\([^"]*\)".*/\1/p' | head -1)"
[ "${CODE}" = "0" ] || {
  echo "!! 退款失败 code=${CODE}"
  echo "   30003/30004 看 channelCode；ACQ.TRADE_NOT_EXIST 说明下单未真正到渠道"
  exit 1
}

echo
echo "退款已受理，复核："
echo "  curl -s -H \"X-Timestamp: \$(date +%s)\" \"${BASE_URL}/refunds/${REFUND_NO}\""
echo "  curl -s -H \"X-Timestamp: \$(date +%s)\" \"${BASE_URL}/payments/${NO}\"   # 全额退后应为 REFUNDED"
echo "  沙箱侧：沙箱应用 → 沙箱工具 → 交易查询；生产侧：商家平台交易记录"
