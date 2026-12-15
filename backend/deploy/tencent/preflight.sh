#!/usr/bin/env bash
# ============================================================================
# Rilapay 服务器侧自检（只读）
#     bash /opt/rilapay/scripts/preflight.sh
# 退出码 = 失败项数量
# ============================================================================
set -uo pipefail

APP_ROOT="/opt/rilapay"
ENV_FILE="${APP_ROOT}/config/rilapay.env"
DOMAIN="rilapay.graddu.com"
PORT=8080
FAILS=0

g() { echo -e "\033[32m[OK  ]\033[0m $*"; }
w() { echo -e "\033[33m[WARN]\033[0m $*"; }
f() { echo -e "\033[31m[FAIL]\033[0m $*"; FAILS=$((FAILS+1)); }
sec() { echo ""; echo -e "\033[36m== $* ==\033[0m"; }
# 以 rilapay 登录时，仅 nginx -t 需要走 sudo 白名单；root 直接执行
priv() { if [ "$(id -u)" -eq 0 ]; then "$@"; else sudo -n "$@"; fi; }

sec "服务与配置"
if [ -f "$ENV_FILE" ]; then
  g "env 文件存在：$ENV_FILE"
  PERM=$(stat -c '%a' "$ENV_FILE")
  if [ "$PERM" = "600" ]; then g "env 权限 600"; else w "env 权限是 $PERM，应改为 600（含商户密钥）"; fi
else
  f "env 文件不存在：$ENV_FILE"
fi

# shellcheck disable=SC1090
set -a; . "$ENV_FILE" 2>/dev/null || true; set +a

if [ "${RILAPAY_CHANNEL_MODE:-}" = "real" ]; then g "CHANNEL_MODE=real"; else f "CHANNEL_MODE=${RILAPAY_CHANNEL_MODE:-空}（真实收款必须 real）"; fi

sec "微信"
[ -n "${WECHAT_MCH_ID:-}" ]              && g "MCH_ID=$WECHAT_MCH_ID"          || f "WECHAT_MCH_ID 未填"
[ "${#WECHAT_API_V3_KEY}" -eq 32 ] 2>/dev/null && g "APIv3 密钥长度 32"        || f "WECHAT_API_V3_KEY 长度不是 32"
[ -n "${WECHAT_MERCHANT_SERIAL_NUMBER:-}" ] && g "证书序列号已填"              || f "WECHAT_MERCHANT_SERIAL_NUMBER 未填"
for p in "${WECHAT_MERCHANT_PRIVATE_KEY_PATH:-}" "${WECHAT_PLATFORM_PUBLIC_KEY_PATH:-}"; do
  if [ -n "$p" ] && [ -f "$p" ]; then g "存在：$p"; else f "缺失：$p"; fi
done
if [ -f "${WECHAT_MERCHANT_PRIVATE_KEY_PATH:-/nonexistent}" ]; then
  grep -q 'BEGIN PRIVATE KEY' "$WECHAT_MERCHANT_PRIVATE_KEY_PATH" && g "商户私钥是 PKCS8" || f "商户私钥不是 PKCS8（需 openssl pkcs8 转换）"
fi
[ -n "${WECHAT_PLATFORM_PUBLIC_KEY_ID:-}" ] && g "公钥ID=$WECHAT_PLATFORM_PUBLIC_KEY_ID" || f "WECHAT_PLATFORM_PUBLIC_KEY_ID 未填"
[ -n "${WECHAT_APP_ID_NATIVE:-}" ] && g "NATIVE AppID=$WECHAT_APP_ID_NATIVE" || w "WECHAT_APP_ID_NATIVE 未填（扫码下单会失败）"

sec "支付宝"
[ -n "${ALIPAY_APP_ID:-}" ] && g "APP_ID=$ALIPAY_APP_ID" || f "ALIPAY_APP_ID 未填"
for p in "${ALIPAY_APP_PRIVATE_KEY_PATH:-}" "${ALIPAY_PUBLIC_KEY_PATH:-}"; do
  if [ -n "$p" ] && [ -f "$p" ]; then g "存在：$p"; else f "缺失：$p"; fi
done

sec "运行身份与权限（不以 root 运行）"
SVC_USER="$(systemctl show -p User --value rilapay 2>/dev/null | tr -d ' ')"
MAIN_PID="$(systemctl show -p MainPID --value rilapay 2>/dev/null | tr -d ' ')"
PROC_USER=""
if [ -n "${MAIN_PID}" ] && [ "${MAIN_PID}" != "0" ]; then
  PROC_USER="$(ps -o user= -p "${MAIN_PID}" 2>/dev/null | tr -d ' ')"
fi
[ "${SVC_USER}" = "rilapay" ] && g "systemd 单元 User=rilapay" || f "systemd 单元 User=${SVC_USER:-未知}（应为 rilapay）"
[ "${PROC_USER}" = "rilapay" ] && g "java 进程以 rilapay 运行" || f "java 进程用户=${PROC_USER:-未知}（应为 rilapay）"
if [ -f "$ENV_FILE" ]; then
  META="$(stat -c '%U:%G %a' "$ENV_FILE" 2>/dev/null)"
  [ "$META" = "rilapay:rilapay 600" ] && g "env 归属/权限 = rilapay:rilapay 600" || w "env 归属/权限为 $META（建议 rilapay:rilapay 600）"
fi
if [ -d "${APP_ROOT}/config/certs" ]; then
  CMETA="$(stat -c '%U %a' "${APP_ROOT}/config/certs" 2>/dev/null)"
  [ "$CMETA" = "rilapay 700" ] && g "config/certs 归属/权限 = rilapay 700" || w "config/certs 为 $CMETA（建议 rilapay 700）"
fi

sec "本机服务"
if systemctl is-active --quiet rilapay; then g "rilapay.service active"; else f "rilapay.service 未运行：systemctl status rilapay"; fi
CODE=$(curl -s -o /dev/null -w '%{http_code}' --max-time 6 "http://127.0.0.1:${PORT}/healthz" || echo 000)
[ "$CODE" = "200" ] && g "127.0.0.1:${PORT}/healthz -> 200" || f "存活探针 HTTP $CODE"

# /v1/** 由 ApiSecurityFilter 保护：必须带秒级 X-Timestamp + 唯一 X-Nonce，
# 否则一律 401（"缺少 X-Timestamp / X-Nonce 请求头"），会被误读成服务未就绪
api_get() {
  curl -s --max-time 8 \
    -H "X-Timestamp: $(date +%s)" \
    -H "X-Nonce: pf-$(date +%s%N)-$RANDOM" \
    "$1" 2>/dev/null
}

sec "渠道真实度（关键）"
CAPS=$(api_get "http://127.0.0.1:${PORT}/v1/capabilities" || echo '')
if echo "$CAPS" | grep -q '"mode":"REAL"\|"mode": "REAL"'; then
  g "存在 REAL 渠道（会产生真实资金）"
elif echo "$CAPS" | grep -q '"mode":"SANDBOX"\|"mode": "SANDBOX"'; then
  w "存在 SANDBOX 渠道，但没有 REAL：接口真实、资金虚拟，收款不进对公账户"
  w "沙箱验证完成后把 ALIPAY_SANDBOX 改为 false 并换成生产 APPID/公钥"
else
  f "没有任何 REAL 渠道（全是 MOCK，不会产生真实资金）"
fi
if echo "$CAPS" | grep -q '"mode":"MOCK"\|"mode": "MOCK"'; then
  w "仍有 MOCK 渠道，明细："
  echo "$CAPS" | tr ',' '\n' | grep -i -E 'reasonMessage|channel|mode' | head -20
fi

sec "Nginx 与 HTTPS"
priv nginx -t >/dev/null 2>&1 && g "nginx 配置语法 OK" || f "nginx -t 失败"
[ -L "/etc/letsencrypt/live/${DOMAIN}/fullchain.pem" ] && g "证书软链存在" || f "证书缺失，跑 enable_https_rilapay.sh"
PC=$(curl -s -o /dev/null -w '%{http_code}' --max-time 8 --resolve "${DOMAIN}:443:127.0.0.1" "https://${DOMAIN}/healthz" || echo 000)
[ "$PC" = "200" ] && g "自环 HTTPS /healthz -> 200" || f "自环 HTTPS /healthz HTTP $PC"

sec "回调入口探活（应返回 400/401 而不是超时）"
for path in wechat alipay; do
  RC=$(curl -s -o /dev/null -w '%{http_code}' --max-time 8 -X POST \
        -H 'Content-Type: application/json' -d '{"probe":true}' \
        "http://127.0.0.1:${PORT}/v1/notify/${path}" || echo 000)
  if [ "$RC" = "000" ]; then f "notify/${path} 无响应"; else g "notify/${path} -> HTTP $RC（有响应即通）"; fi
done

echo ""
if [ "$FAILS" -eq 0 ]; then
  echo -e "\033[32m结论：全部通过，可以下单验证真实收款。\033[0m"
else
  echo -e "\033[31m结论：$FAILS 项失败，修完再下单。\033[0m"
fi
exit "$FAILS"
