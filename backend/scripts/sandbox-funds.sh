#!/usr/bin/env bash
# 查看当前资金明细：从线上库只读副本汇总每笔订单的实收/退款/净入账，并列出退款流水。
# 不停服、不写库；所有金额单位为「分」。
#
# 用法：bash sandbox-funds.sh [列出条数，默认 20]
set -euo pipefail
HOST="${RILAPAY_HOST:-root@1.15.51.79}"
LIMIT="${1:-20}"

ssh -o BatchMode=yes -o ConnectTimeout=10 "$HOST" "bash -s -- $LIMIT" <<'REMOTE'
set -e
LIMIT="$1"
WORK=/tmp/rilapay-funds
rm -rf "$WORK" && mkdir -p "$WORK"
cp /opt/rilapay/data/rilapay.mv.db "$WORK/copy.mv.db"
JAR="$(ls /opt/rilapay/current/*.jar | head -1)"
cd "$WORK"
unzip -o -q "$JAR" 'BOOT-INF/lib/h2-*.jar' -d "$WORK"
H2="$(ls "$WORK"/BOOT-INF/lib/h2-*.jar | head -1)"
sql() {
  java -cp "$H2" org.h2.tools.Shell \
    -url "jdbc:h2:file:$WORK/copy;MODE=MySQL;IFEXISTS=TRUE" -user sa -password "" \
    -sql "$1"
}
echo "=== 资金汇总（单位：分） ==="
sql "SELECT COUNT(*) AS 订单总数, SUM(CASE WHEN STATUS='PAID' THEN 1 ELSE 0 END) AS 已支付, SUM(CASE WHEN STATUS='REFUNDING' THEN 1 ELSE 0 END) AS 退款中, SUM(CASE WHEN STATUS='REFUNDED' THEN 1 ELSE 0 END) AS 已全退, SUM(CASE WHEN STATUS IN ('INIT','PAYING') THEN 1 ELSE 0 END) AS 待支付, SUM(CASE WHEN STATUS='CLOSED' THEN 1 ELSE 0 END) AS 已关闭, COALESCE(SUM(PAID_AMOUNT),0) AS 实收合计, COALESCE(SUM(REFUNDED_AMOUNT),0) AS 已退合计, COALESCE(SUM(CASE WHEN STATUS IN ('PAID','REFUNDING','REFUNDED') THEN PAID_AMOUNT-REFUNDED_AMOUNT ELSE 0 END),0) AS 净入账 FROM PAY_ORDER;"
echo
echo "=== 最近 ${LIMIT} 笔订单 ==="
sql "SELECT OUT_TRADE_NO, CHANNEL, CHANNEL_MODE, STATUS, AMOUNT, PAID_AMOUNT AS PAID, REFUNDED_AMOUNT AS REFUNDED, CHANNEL_TRADE_NO, FORMATDATETIME(CREATED_AT,'yyyy-MM-dd HH:mm:ss') AS CREATED_AT FROM PAY_ORDER ORDER BY CREATED_AT DESC LIMIT ${LIMIT};"
echo
echo "=== 最近 ${LIMIT} 笔退款 ==="
sql "SELECT OUT_REFUND_NO, OUT_TRADE_NO, STATUS, REFUND_AMOUNT, TOTAL_AMOUNT, CHANNEL_REFUND_NO, FORMATDATETIME(CREATED_AT,'yyyy-MM-dd HH:mm:ss') AS CREATED_AT FROM REFUND_ORDER ORDER BY CREATED_AT DESC LIMIT ${LIMIT};"
REMOTE
