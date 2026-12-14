#!/usr/bin/env bash
# ============================================================================
# Rilapay 服务器首次初始化（Ubuntu 22.04 / 1.15.51.79）
#
# 在服务器上以 root 执行：
#     bash install_rilapay.sh
#
# 幂等：可重复执行，不会覆盖已有的 config/rilapay.env 与证书。
# ============================================================================
set -euo pipefail

APP_ROOT="/opt/rilapay"
DOMAIN="rilapay.graddu.com"
JAR_NAME="rilapay-backend.jar"

log()  { echo -e "\033[32m[INFO]\033[0m $*"; }
warn() { echo -e "\033[33m[WARN]\033[0m $*"; }
die()  { echo -e "\033[31m[FAIL]\033[0m $*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "请用 root 执行"

log "1/7 安装依赖（JDK17 / Nginx / lego / 工具）"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq --no-install-recommends openjdk-17-jre-headless nginx curl ca-certificates rsync >/dev/null

if ! command -v lego >/dev/null 2>&1; then
  if apt-get install -y -qq --no-install-recommends lego >/dev/null 2>&1; then
    log "  lego 已从 apt 安装"
  else
    warn "  apt 源没有 lego，改为下载官方二进制"
    LGO_VER="4.21.0"
    ARCH="$(dpkg --print-architecture)"   # amd64 / arm64
    TMP="$(mktemp -d)"
    curl -fsSL "https://github.com/go-acme/lego/releases/download/v${LGO_VER}/lego_v${LGO_VER}_linux_${ARCH}.tar.gz" \
      -o "${TMP}/lego.tar.gz" || die "lego 下载失败，请检查服务器出网"
    tar -xzf "${TMP}/lego.tar.gz" -C "${TMP}" lego
    install -m 0755 "${TMP}/lego" /usr/local/bin/lego
    rm -rf "${TMP}"
  fi
fi
java -version 2>&1 | head -1
nginx -v 2>&1 | head -1

log "2/7 创建目录结构"
mkdir -p "${APP_ROOT}"/{current,releases,config/certs,data,logs,certs,scripts}
chmod 700 "${APP_ROOT}/config"

log "3/7 生成运行配置（已存在则跳过，避免覆盖线上密钥）"
if [ -f "${APP_ROOT}/config/rilapay.env" ]; then
  warn "  ${APP_ROOT}/config/rilapay.env 已存在，保留原文件"
else
  cp "$(dirname "$0")/env.rilapay.example" "${APP_ROOT}/config/rilapay.env"
  SECRET="$(openssl rand -hex 32 2>/dev/null || head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  sed -i "s|REPLACE_WITH_OPENSSL_RAND_HEX_32|${SECRET}|" "${APP_ROOT}/config/rilapay.env"
  chmod 600 "${APP_ROOT}/config/rilapay.env"
  log "  已生成 rilapay.env（event_secret 已随机化），仍需填写商户参数"
fi

log "4/7 安装 systemd 服务"
cp "$(dirname "$0")/rilapay.service" /etc/systemd/system/rilapay.service
systemctl daemon-reload
systemctl enable rilapay.service >/dev/null

log "5/7 安装 Nginx 站点配置"
NGX_SRC="$(dirname "$0")/rilapay.graddu.com.conf"
if [ ! -f "$NGX_SRC" ]; then
  NGX_SRC="$(dirname "$0")/../nginx/rilapay.graddu.com.conf"
fi
[ -f "$NGX_SRC" ] || die "找不到 rilapay.graddu.com.conf（应与 tencent/ 同级的 nginx/ 目录下）"
cp "$NGX_SRC" /etc/nginx/sites-available/${DOMAIN}
ln -sfn /etc/nginx/sites-available/${DOMAIN} /etc/nginx/sites-enabled/${DOMAIN}
# 默认站点会抢 80，先摘掉
rm -f /etc/nginx/sites-enabled/default
mkdir -p /var/www/certbot

log "6/7 检查 80/443 是否被占用"
ss -lntp | grep -E ':(80|443)\s' || warn "  80/443 当前无监听"

log "7/7 完成"
cat <<'EOF'

下一步（按顺序）：

  A. 签发 HTTPS 证书（必须，因为 80 端口被备案网关拦截，HTTP-01 走不通）：
       bash enable_https_rilapay.sh

  B. 上传 jar 并启动（在你的 Windows 机器上执行）：
       .\deploy_rilapay.ps1

  C. 填入商户参数（服务器上）：
       vim /opt/rilapay/config/rilapay.env
       把 apiclient_key.pem / wechatpay_pub_key.pem / 支付宝两个 pem
       放到 /opt/rilapay/config/certs/ 下，然后：
       chmod 600 /opt/rilapay/config/certs/*.pem
       systemctl restart rilapay

  D. 线上自检：
       bash /opt/rilapay/scripts/deploy/tencent/preflight.sh
EOF
