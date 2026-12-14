#!/usr/bin/env bash
# 支付宝「支付成功 → PAID」回调链路一键回归测试。
#
# 自动起一个隔离的本地实例（独立端口 + 独立 H2 库 + 验签公钥临时指向应用公钥），
# 跑完 6 项链路验证后自动停实例、保留日志，绝不触碰线上配置与数据。
#
# 用法：bash backend/scripts/verify-paid-chain.sh [端口]
#   端口默认 18099，避免与本地开发/冒烟实例冲突。
set -euo pipefail

PORT="${1:-18099}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
JAR="$ROOT/backend/target/rilapay-backend-0.1.0.jar"
CERTS="$ROOT/backend/config/certs"
WORK="${TMPDIR:-/tmp}/rilapay-verify-paid-$PORT"
TOKEN="cbtest"

if [ ! -f "$JAR" ]; then
  echo "[ERROR] 未找到 $JAR，请先 cd backend && mvn -o -q -DskipTests package"
  exit 2
fi
for f in alipay_app_private_key.pem alipay_app_public_key.pem; do
  if [ ! -f "$CERTS/$f" ]; then echo "[ERROR] 缺证书 $CERTS/$f"; exit 2; fi
done

rm -rf "$WORK" && mkdir -p "$WORK"
PID_FILE="$WORK/app.pid"

cleanup() {
  if [ -f "$PID_FILE" ]; then
    PID="$(cat "$PID_FILE")"
    if kill -0 "$PID" 2>/dev/null; then
      kill "$PID" 2>/dev/null || true
      sleep 1
    fi
    # Git Bash + Windows: kill 可能停不掉 java.exe，用 taskkill 兜底
    if kill -0 "$PID" 2>/dev/null && command -v taskkill >/dev/null 2>&1; then
      taskkill //PID "$PID" //T //F >/dev/null 2>&1 || true
    fi
  fi
}
trap cleanup EXIT

echo "[1/4] 启动隔离实例 port=$PORT work=$WORK"
env -u CODEBUDDY_MCP_CONFIG -u BAGGAGE \
  SERVER_PORT="$PORT" \
  RILAPAY_CHANNEL_MODE=auto \
  CONSOLE_ADMIN_TOKEN="$TOKEN" \
  RILAPAY_PUBLIC_BASE_URL="http://127.0.0.1:$PORT" \
  ALIPAY_APP_ID="${ALIPAY_APP_ID:-9021000163685784}" \
  ALIPAY_APP_PRIVATE_KEY_PATH="$CERTS/alipay_app_private_key.pem" \
  ALIPAY_PUBLIC_KEY_PATH="$CERTS/alipay_app_public_key.pem" \
  ALIPAY_SANDBOX=true \
  ALIPAY_NOTIFY_URL="http://127.0.0.1:$PORT/v1/notify/alipay" \
  RILAPAY_NOTIFY_IP_WHITELIST= \
  java -jar "$JAR" \
  --spring.datasource.url="jdbc:h2:file:$WORK/rilapay;MODE=MySQL;AUTO_RECONNECT=TRUE" \
  > "$WORK/app.log" 2>&1 &
echo $! > "$PID_FILE"

echo "[2/4] 等待就绪"
OK=0
for i in $(seq 1 40); do
  if curl -sf --max-time 2 "http://127.0.0.1:$PORT/healthz" >/dev/null 2>&1; then OK=1; break; fi
  sleep 1
done
if [ "$OK" != 1 ]; then
  echo "[ERROR] 实例未就绪，日志尾部："; tail -40 "$WORK/app.log"; exit 3
fi

echo "[3/4] 运行回调链路验证"
python3 "$ROOT/backend/scripts/verify-paid-chain.py" "http://127.0.0.1:$PORT" "$TOKEN"

echo "[4/4] 完成；实例将停止，日志：$WORK/app.log"
