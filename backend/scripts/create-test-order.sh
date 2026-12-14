#!/usr/bin/env bash
# 创建一笔真实测试订单（默认 0.1 元 = 10 分），用于 Android 支付宝 APP 支付联调。
#
# 用法：
#   bash create-test-order.sh                 # 0.1 元，支付宝 APP
#   AMOUNT_FEN=1 bash create-test-order.sh    # 1 分
#   CHANNEL=WECHAT SCENE=APP bash create-test-order.sh
#
# 前置：服务端 /v1/capabilities 里目标渠道 mode 必须是 REAL，否则拿到的是占位 orderStr。
set -euo pipefail

BASE_URL="${BASE_URL:-https://rilapay.graddu.com/v1}"
CHANNEL="${CHANNEL:-ALIPAY}"
SCENE="${SCENE:-APP}"
AMOUNT_FEN="${AMOUNT_FEN:-10}"
SUBJECT="${SUBJECT:-Rilapay 真机联调 0.1 元}"
NO="${OUT_TRADE_NO:-RTEST$(date +%Y%m%d%H%M%S)$$}"

TS="$(date +%s)"
NONCE="cli$(date +%s%N)$RANDOM"

echo "== 1. 确认渠道模式 =="
CAPS="$(curl -sS --max-time 15 -H "X-Timestamp: ${TS}" -H "X-Nonce: caps-${NONCE}" "${BASE_URL}/capabilities")"
if printf '%s' "${CAPS}" | grep -q '"mode":"REAL"'; then
  echo "渠道模式 REAL（会产生真实资金）✅"
elif printf '%s' "${CAPS}" | grep -q '"mode":"SANDBOX"'; then
  echo "渠道模式 SANDBOX（支付宝官方沙箱：接口真实，资金虚拟，不进对公账户）"
  echo "  沙箱验证支付+退款通过后，改 ALIPAY_SANDBOX=false 并用生产 APPID/公钥才能收真钱"
elif printf '%s' "${CAPS}" | grep -q '"mode":"MOCK"'; then
  echo "!! 渠道为 MOCK：orderStr 是占位值，拉起支付宝只会提示「系统繁忙」"
  printf '%s\n' "${CAPS}" | head -c 400
  exit 1
else
  echo "!! 取不到渠道模式"; printf '%s\n' "${CAPS}" | head -c 400; exit 1
fi

echo
echo "== 2. 创建订单 ${NO}：${CHANNEL}/${SCENE} ${AMOUNT_FEN} 分 =="
BODY="{\"outTradeNo\":\"${NO}\",\"channel\":\"${CHANNEL}\",\"scene\":\"${SCENE}\",\"amount\":${AMOUNT_FEN},\"currency\":\"CNY\",\"subject\":\"${SUBJECT}\"}"
RESP="$(curl -sS --max-time 25 -X POST "${BASE_URL}/payments" \
  -H "Content-Type: application/json" \
  -H "X-Timestamp: ${TS}" \
  -H "X-Nonce: ${NONCE}" \
  -H "Idempotency-Key: ${NO}" \
  -d "${BODY}")"

printf '%s\n' "${RESP}" | head -c 1200
echo

CODE="$(printf '%s' "${RESP}" | sed -n 's/.*"code":"\([^"]*\)".*/\1/p' | head -1)"
if [ "${CODE}" != "0" ]; then
  echo "!! 下单失败 code=${CODE}"
  echo "   10001/10002 → 参数；30001/30002 → 渠道未签约或缺参数（看 channelCode）"
  exit 1
fi

echo
echo "订单号：${NO}"
echo "订单状态查询：curl -s -H \"X-Timestamp: \$(date +%s)\" \"${BASE_URL}/payments/${NO}\""
echo
echo "若 channelParams.orderStr 非空，App 点「支付宝支付」即可拉起收银台；"
echo "也可直接贴给 Android 端："
printf '%s' "${RESP}" | sed -n 's/.*"orderStr":"\([^"]*\)".*/\1/p' | head -1
