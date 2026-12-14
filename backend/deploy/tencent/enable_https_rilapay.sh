#!/usr/bin/env bash
# ============================================================================
# 为 rilapay.graddu.com 签发 / 续期 Let's Encrypt 证书并启用 HTTPS
#
# 为什么不用 HTTP-01（certbot --nginx）：
#   本机 80 端口存在被云备案网关拦截的情况（实测 curl http:// 返回 Empty reply），
#   HTTP-01 校验拿不到 /.well-known/acme-challenge/xxx，必然失败。
#   因此改用 TLS-ALPN-01（lego --tls），直接在 443 完成校验，不依赖 80。
#
# 代价：签发瞬间需要停 nginx 让出 443，约 5~15 秒。
# ============================================================================
set -euo pipefail

DOMAIN="rilapay.graddu.com"
EMAIL="${CERT_EMAIL:-hjp9221@163.com}"
APP_ROOT="/opt/rilapay"
CERT_DIR="${APP_ROOT}/certs"

log() { echo -e "\033[32m[INFO]\033[0m $*"; }
die() { echo -e "\033[31m[FAIL]\033[0m $*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "请用 root 执行"
command -v lego >/dev/null 2>&1 || die "lego 未安装，请先执行 install_rilapay.sh"

mkdir -p "${CERT_DIR}" "/etc/letsencrypt/live/${DOMAIN}"

# 释放 443：TLS-ALPN-01 需要 lego 自己监听 443
log "停止 nginx 以释放 443"
systemctl stop nginx || true
restore() { systemctl start nginx || true; }
trap restore EXIT

log "申请/续期证书（TLS-ALPN-01）"
if [ -f "${CERT_DIR}/certificates/${DOMAIN}.crt" ]; then
  lego --email "${EMAIL}" --accept-tos --domains "${DOMAIN}" --tls --path "${CERT_DIR}" renew --days 30 || \
    lego --email "${EMAIL}" --accept-tos --domains "${DOMAIN}" --tls --path "${CERT_DIR}" run
else
  lego --email "${EMAIL}" --accept-tos --domains "${DOMAIN}" --tls --path "${CERT_DIR}" run
fi

log "软链证书到 /etc/letsencrypt/live/${DOMAIN}/"
ln -sfn "${CERT_DIR}/certificates/${DOMAIN}.crt" "/etc/letsencrypt/live/${DOMAIN}/fullchain.pem"
ln -sfn "${CERT_DIR}/certificates/${DOMAIN}.key" "/etc/letsencrypt/live/${DOMAIN}/privkey.pem"
chmod 600 "${CERT_DIR}/certificates/${DOMAIN}.key"

log "校验 Nginx 配置并启动"
nginx -t
trap - EXIT
systemctl start nginx
sleep 1

log "本机自检"
# 只校验 TLS 层：后端未发布时 / 会返回 502，这属于"HTTPS 已通、应用未就绪"，不能判为证书失败
LOCAL_CODE="$(curl -s -o /dev/null -w '%{http_code}' --max-time 8 \
  --resolve "${DOMAIN}:443:127.0.0.1" "https://${DOMAIN}/" 2>/dev/null || echo 000)"
if [ "${LOCAL_CODE}" = "000" ]; then
  TLS_PROBE="$(echo | timeout 8 openssl s_client -connect 127.0.0.1:443 -servername "${DOMAIN}" 2>&1 || true)"
  if printf '%s' "${TLS_PROBE}" | grep -q "Verify return code: 0 (ok)"; then
    log "  自环 TLS 通过（证书链有效）"
  else
    die "  自环 HTTPS 失败：127.0.0.1:443 TLS 握手不通过，看 /var/log/nginx/error.log"
  fi
else
  log "  自环 HTTPS 通过（本机 HTTP ${LOCAL_CODE}）"
  if [ "${LOCAL_CODE}" = "502" ] || [ "${LOCAL_CODE}" = "503" ]; then
    log "  说明：${LOCAL_CODE} 是 Nginx 正常、后端 8080 未启动（jar 尚未发布），不是证书问题"
  fi
fi

log "公网自检"
CODE="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "https://${DOMAIN}/v1/capabilities" || echo 000)"
log "  https://${DOMAIN}/v1/capabilities -> HTTP ${CODE}"

log "安装续期定时任务"
cat > /etc/cron.d/rilapay-cert <<CRON
# 每月 1 日 04:17 续期（lego renew --days 30 会在到期前 30 天才真正续）
17 4 1 * * root /usr/bin/env bash ${APP_ROOT}/scripts/enable_https_rilapay.sh >> ${APP_ROOT}/logs/cert.log 2>&1
CRON
cp "$0" "${APP_ROOT}/scripts/enable_https_rilapay.sh" 2>/dev/null || true
chmod +x "${APP_ROOT}/scripts/enable_https_rilapay.sh" 2>/dev/null || true

echo ""
log "HTTPS 已启用：https://${DOMAIN}/"
echo "请在你的 Windows 机器上验证一次公网 TLS："
echo "  curl -sI https://${DOMAIN}/v1/capabilities"
