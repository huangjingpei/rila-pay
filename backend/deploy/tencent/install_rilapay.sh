#!/usr/bin/env bash
# ============================================================================
# Rilapay 服务器首次初始化（Ubuntu 22.04+ / 1.15.51.79）
#
# 在服务器上以 root 执行（首次装机 / 证书签发 / Nginx 变更才需要 root）：
#     bash install_rilapay.sh
#
# 幂等：可重复执行，不会覆盖已有的 config/rilapay.env 与证书。
# 日常发布请用低权限用户 rilapay（见 deploy.sh / docs/27）。
# ============================================================================
set -euo pipefail

APP_ROOT="/opt/rilapay"
DOMAIN="rilapay.graddu.com"
JAR_NAME="rilapay-backend.jar"
APP_USER="rilapay"

log()  { echo -e "\033[32m[INFO]\033[0m $*"; }
warn() { echo -e "\033[33m[WARN]\033[0m $*"; }
die()  { echo -e "\033[31m[FAIL]\033[0m $*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "请用 root 执行"

log "1/9 安装依赖（JDK17 / Nginx / lego / 工具）"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq --no-install-recommends openjdk-17-jre-headless nginx curl ca-certificates rsync sudo >/dev/null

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

log "2/9 创建专用低权限运行/部署用户 ${APP_USER}"
if id -u "${APP_USER}" >/dev/null 2>&1; then
  log "  用户 ${APP_USER} 已存在"
else
  useradd -m -s /bin/bash "${APP_USER}"
  warn "  已创建用户 ${APP_USER}，尚未设置密码；需要密码登录/部署前请执行：passwd ${APP_USER}"
fi
chmod 750 "/home/${APP_USER}"

# 把 root 已授权的公钥复用给 rilapay，保证原有的免密部署可无缝切换
if [ -s /root/.ssh/authorized_keys ] && [ ! -s "/home/${APP_USER}/.ssh/authorized_keys" ]; then
  install -d -m 700 -o "${APP_USER}" -g "${APP_USER}" "/home/${APP_USER}/.ssh"
  install -m 600 -o "${APP_USER}" -g "${APP_USER}" /root/.ssh/authorized_keys "/home/${APP_USER}/.ssh/authorized_keys"
  log "  已把 root 的 authorized_keys 复制给 ${APP_USER}（免密登录可用）"
fi

log "3/9 创建目录结构并收紧权限"
mkdir -p "${APP_ROOT}"/{current,releases,config/certs,data,logs,certs,scripts}
# 根目录：root:rilapay 750，允许 rilapay 进入但不允许改写顶层
chown root:"${APP_USER}" "${APP_ROOT}"
chmod 750 "${APP_ROOT}"

# 部署/运行可写目录归属 rilapay
chown -R "${APP_USER}:${APP_USER}" \
  "${APP_ROOT}/current" "${APP_ROOT}/releases" "${APP_ROOT}/config" "${APP_ROOT}/data" "${APP_ROOT}/logs"
chmod 700 "${APP_ROOT}/config" "${APP_ROOT}/config/certs"
chmod 750 "${APP_ROOT}/data" "${APP_ROOT}/logs"

# 脚本目录与 ACME TLS 证书目录保持 root 独占：即使 rilapay 被攻陷也读不到 TLS 私钥、改不了脚本
chown -R root:root "${APP_ROOT}/scripts" "${APP_ROOT}/certs"
chmod 700 "${APP_ROOT}/certs"
chmod 755 "${APP_ROOT}/scripts"

log "4/9 生成运行配置（已存在则跳过，避免覆盖线上密钥）"
if [ -f "${APP_ROOT}/config/rilapay.env" ]; then
  warn "  ${APP_ROOT}/config/rilapay.env 已存在，保留原文件"
else
  cp "$(dirname "$0")/env.rilapay.example" "${APP_ROOT}/config/rilapay.env"
  SECRET="$(openssl rand -hex 32 2>/dev/null || head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  sed -i "s|REPLACE_WITH_OPENSSL_RAND_HEX_32|${SECRET}|" "${APP_ROOT}/config/rilapay.env"
  log "  已生成 rilapay.env（event_secret 已随机化），仍需填写商户参数"
fi
chown "${APP_USER}:${APP_USER}" "${APP_ROOT}/config/rilapay.env"
chmod 600 "${APP_ROOT}/config/rilapay.env"
if ls "${APP_ROOT}"/config/certs/*.pem >/dev/null 2>&1; then
  chown "${APP_USER}:${APP_USER}" "${APP_ROOT}"/config/certs/*.pem
  chmod 600 "${APP_ROOT}"/config/certs/*.pem
fi

log "5/9 安装 sudo 白名单（仅固定命令，无通用 root 权限）"
SYSTEMCTL_BIN="$(command -v systemctl)"
NGINX_BIN="$(command -v nginx)"
cat > /etc/sudoers.d/rilapay <<SUDOERS
# Rilapay 部署用户最小权限：只允许无密码执行服务重启与 Nginx 只读校验，其他一律拒绝
${APP_USER} ALL=(root) NOPASSWD: ${SYSTEMCTL_BIN} restart rilapay, ${SYSTEMCTL_BIN} start rilapay, ${NGINX_BIN} -t
SUDOERS
chmod 440 /etc/sudoers.d/rilapay
visudo -cf /etc/sudoers.d/rilapay >/dev/null || die "sudoers 语法校验失败"
log "  已写入 /etc/sudoers.d/rilapay"

log "6/9 加固 SSH（禁止 root 密码登录，保留密钥登录用于初始化/应急）"
mkdir -p /etc/ssh/sshd_config.d
cat > /etc/ssh/sshd_config.d/60-rilapay-hardening.conf <<'SSHD'
# 禁止 root 通过密码登录（密钥/应急控制台不受影响），降低 root 被暴破的风险
PermitRootLogin prohibit-password
MaxAuthTries 4
X11Forwarding no
SSHD
if sshd -t; then
  systemctl reload ssh 2>/dev/null || systemctl reload sshd 2>/dev/null || warn "  sshd 重载失败，请手动 systemctl reload ssh"
else
  rm -f /etc/ssh/sshd_config.d/60-rilapay-hardening.conf
  die "sshd 配置校验失败，已回退新增的加固片段"
fi

log "7/9 安装 systemd 服务（User=${APP_USER} + 沙箱加固）"
cp "$(dirname "$0")/rilapay.service" /etc/systemd/system/rilapay.service
systemctl daemon-reload
systemctl enable rilapay.service >/dev/null

log "8/9 安装 Nginx 站点配置"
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

log "9/9 检查 80/443 是否被占用"
ss -lntp | grep -E ':(80|443)\s' || warn "  80/443 当前无监听"

cat <<EOF

下一步（按顺序）：

  A. 给 ${APP_USER} 设置登录/部署密码（install 不写死密码）：
       passwd ${APP_USER}

  B. 签发 HTTPS 证书（必须，因为 80 端口被备案网关拦截，HTTP-01 走不通；需 root）：
       bash enable_https_rilapay.sh

  C. 上传 jar 并启动（在你的 Windows 机器上执行，默认以 ${APP_USER} 免密部署）：
       bash deploy.sh --full

  D. 填入商户参数（用 ${APP_USER} 或 root 均可编辑，文件归属 ${APP_USER}）：
       vim ${APP_ROOT}/config/rilapay.env
       把 pem 放到 ${APP_ROOT}/config/certs/ 下（归属 ${APP_USER}:${APP_USER}，权限 600），然后：
       chmod 600 ${APP_ROOT}/config/certs/*.pem
       sudo -n systemctl restart rilapay

  E. 线上自检：
       bash deploy.sh --preflight
EOF
