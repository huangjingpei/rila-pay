#!/usr/bin/env bash
# ============================================================================
# Rilapay 生产发布脚本（本地构建 + 上传 + 原子切换 + 健康检查失败自动回滚 + 公网验收）
#
# 用法与 VocalGenie 的 deploy.sh 对齐：模式 flag + 辅助 flag + rollback 可选位置参数
# 适用环境：Windows Git Bash / macOS / Linux
#
# 服务器：1.15.51.79 / 域名：rilapay.graddu.com
# 部署身份：默认低权限用户 rilapay（仅白名单 sudo 可 restart 服务、nginx -t）；
#           --bootstrap / --nginx-only / --sync-nginx 属系统级操作，仍需 root。
# 远端布局：/opt/rilapay/{current,releases,config,data,logs,certs,scripts}
#           systemd 单元 rilapay.service（User=rilapay），软链 current/rilapay-backend.jar
#
# 与同目录 deploy_rilapay.ps1 等价（Windows PowerShell 版），两者任选其一。
# ============================================================================
# 用 sh 执行时自动切回 bash（本脚本使用 [[ ]]、数组、BASH_SOURCE）
if [ -z "${BASH_VERSION:-}" ]; then
  exec bash "$0" "$@"
fi
set -euo pipefail

# 彻底禁用 Windows Git Bash (MSYS2) 路径自动改写（防止 /v1/ 被改成 C:/Program Files/Git/v1/）
export MSYS_NO_PATHCONV=1
export MSYS2_ARG_CONV_EXCL="*"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEPLOY_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
BACKEND_DIR="$(cd "${DEPLOY_DIR}/.." && pwd)"
REPO_ROOT="$(cd "${BACKEND_DIR}/.." && pwd)"
ENV_FILE="${SCRIPT_DIR}/env.deploy.sh"
ENV_EXAMPLE="${SCRIPT_DIR}/env.deploy.sh.example"

usage() {
  cat <<'USAGE'
用法: bash deploy.sh [模式] [辅助选项]

模式（默认 --full，后指定的生效）:
  --full             构建并发布后端 JAR（含配置检查 + 公网验收）
  --backend-only     同 --full（仅后端项目，保留该别名以兼容原用法）
  --bootstrap        首次初始化服务器：装 JDK17/Nginx/lego + systemd + 站点 + 签 HTTPS 证书
  --status           查看远程服务状态 / 当前版本 / 渠道模式 / 证书有效期（不发布）
  --rollback [ts]    回滚后端到指定发布版本（ts 为 releases 时间戳，缺省回滚到上一版本）
  --preflight        在服务器上执行只读自检（重点：是否真有 REAL 渠道）
  --config-only      仅同步 config/rilapay.env 与证书，不发布
  --nginx-only       仅同步 Nginx 站点配置并热重载

辅助选项（可与发布模式组合）:
  --sync-config      发布前先同步 config/rilapay.env 与 config/certs/*.pem
  --sync-nginx       发布后同步 Nginx 配置并热重载（nginx -t 通过才 reload）
  --skip-build       跳过 mvn package，直接复用 target/ 下已有 JAR
  --help, -h         显示本帮助

说明:
  - 配置从 tencent/env.deploy.sh 读取；文件不存在时自动从 env.deploy.sh.example 生成。
  - 首次部署顺序：--bootstrap → 填 config/rilapay.env 与 certs/*.pem → --sync-config → --full
  - 发布后若 /v1/capabilities 出现 "mode":"MOCK" 会红字告警：带 MOCK 测真实收款会得到假成功。

示例:
  bash deploy.sh                                              # 全量发布
  bash deploy.sh --bootstrap                                  # 首次初始化（装机 + 证书）
  bash deploy.sh --status                                     # 查看远程状态
  bash deploy.sh --rollback                                   # 回滚到上一版本
  bash deploy.sh --rollback 20261215005800                    # 回滚到指定时间戳版本
  bash deploy.sh --sync-config --full                         # 先同步配置再发布
  bash deploy.sh --skip-build --sync-nginx                    # 复用已有 JAR 并更新 Nginx
  bash deploy.sh --preflight                                  # 线上只读自检
  bash deploy.sh --config-only                                # 只同步配置与证书
USAGE
}

# --help 前置拦截：env 尚未创建时也能查看用法
for a in "$@"; do
  case "${a}" in
    --help|-h) usage; exit 0 ;;
  esac
done

# ---------------- 读取发布配置 ----------------
if [[ ! -f "${ENV_FILE}" ]]; then
  [[ -f "${ENV_EXAMPLE}" ]] || { echo "缺少 ${ENV_FILE}，且找不到模板 ${ENV_EXAMPLE}" >&2; exit 1; }
  cp "${ENV_EXAMPLE}" "${ENV_FILE}"
  printf '\033[0;33m[deploy]\033[0m 已生成 %s（默认指向 1.15.51.79 / rilapay.graddu.com，需要改动请编辑它）\n' "${ENV_FILE}"
fi
# shellcheck disable=SC1090
. "${ENV_FILE}"

SERVER_IP="${SERVER_IP:?请在 env.deploy.sh 中填写 SERVER_IP}"
SERVER_USER="${SERVER_USER:-rilapay}"
SSH_PORT="${SSH_PORT:-22}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/id_rsa}"
REMOTE_ROOT="${REMOTE_ROOT:-/opt/rilapay}"
DOMAIN="${DOMAIN:?请在 env.deploy.sh 中填写 DOMAIN}"
APP_PORT="${APP_PORT:-8080}"
SERVICE_NAME="${SERVICE_NAME:-rilapay}"
JAR_NAME="${JAR_NAME:-rilapay-backend.jar}"
HEALTH_PATH="${HEALTH_PATH:-/v1/capabilities}"
KEEP_RELEASES="${KEEP_RELEASES:-5}"
MVN_ARGS="${MVN_ARGS:--B -o -DskipTests}"
CERT_EMAIL="${CERT_EMAIL:-}"

MODE="full"
SYNC_CONFIG="0"
SYNC_NGINX="0"
SKIP_BUILD="0"
ARG_VALUE=""

for arg in "$@"; do
  case "${arg}" in
    --full)           MODE="full" ;;
    --backend-only)   MODE="full" ;;
    --bootstrap)      MODE="bootstrap" ;;
    --status)         MODE="status" ;;
    --rollback)       MODE="rollback" ;;
    --preflight)      MODE="preflight" ;;
    --config-only)    MODE="config" ;;
    --nginx-only)     MODE="nginx" ;;
    --sync-config)    SYNC_CONFIG="1" ;;
    --sync-nginx)     SYNC_NGINX="1" ;;
    --skip-build)     SKIP_BUILD="1" ;;
    *)
      if [[ "${MODE}" == "rollback" && -z "${ARG_VALUE}" ]]; then
        ARG_VALUE="${arg}"
      else
        echo "未知参数: ${arg}" >&2
        echo "支持: --full --backend-only --bootstrap --status --rollback [ts] --preflight --config-only --nginx-only --sync-config --sync-nginx --skip-build --help" >&2
        exit 1
      fi
      ;;
  esac
done

log()  { printf '\033[0;32m[deploy]\033[0m %s\n' "$*"; }
warn() { printf '\033[0;33m[deploy]\033[0m %s\n' "$*"; }
die()  { printf '\033[0;31m[deploy][ERROR]\033[0m %s\n' "$*" >&2; exit 1; }

if [[ "${SYNC_CONFIG}" == "1" && ( "${MODE}" == "status" || "${MODE}" == "rollback" || "${MODE}" == "bootstrap" || "${MODE}" == "preflight" ) ]]; then
  warn "忽略 --sync-config（仅在发布/--config-only 模式下生效）"
  SYNC_CONFIG="0"
fi
if [[ "${SYNC_NGINX}" == "1" && ( "${MODE}" == "status" || "${MODE}" == "rollback" || "${MODE}" == "bootstrap" || "${MODE}" == "preflight" ) ]]; then
  warn "忽略 --sync-nginx（仅在发布/--nginx-only 模式下生效）"
  SYNC_NGINX="0"
fi

# 首次初始化 / 签发证书 / 写 Nginx 配置属于系统级操作，必须 root；
# 日常发布、回滚、同步运行配置与证书、自检均使用低权限用户 rilapay。
if [[ "${SERVER_USER}" != "root" ]]; then
  if [[ "${MODE}" == "bootstrap" || "${MODE}" == "nginx" || "${SYNC_NGINX}" == "1" ]]; then
    die "该操作需要 root（会改系统包/systemd/Nginx）：请把 env.deploy.sh 的 SERVER_USER 临时改为 root 再执行，或在服务器上用 root 执行 install_rilapay.sh / enable_https_rilapay.sh"
  fi
fi

REMOTE="${SERVER_USER}@${SERVER_IP}"
# 提示信息用 POSIX 路径（Git Bash 下 ssh-copy-id 不认 C:/ 形式），必须先于 cygpath 化保存
SSH_KEY_HINT="${SSH_KEY}"
SSH_OPTS=(-p "${SSH_PORT}" -o ConnectTimeout=10 -o StrictHostKeyChecking=accept-new -o BatchMode=yes)
SCP_OPTS=(-P "${SSH_PORT}" -o ConnectTimeout=10 -o StrictHostKeyChecking=accept-new -o BatchMode=yes)
if [[ -n "${SSH_KEY}" && -f "${SSH_KEY}" ]]; then
  # Windows 自带 OpenSSH 不认 MSYS 的 /c/Users/... 路径，统一转成 C:/Users/... 形式
  if command -v cygpath >/dev/null 2>&1; then SSH_KEY="$(cygpath -m "${SSH_KEY}")"; fi
  SSH_OPTS+=(-i "${SSH_KEY}")
  SCP_OPTS+=(-i "${SSH_KEY}")
fi

# 以原生程序（mvn）方式执行：临时取消 MSYS 路径改写开关，
# 否则 Maven 收到的 -classpath 是 /c/... 形式，java 会报"找不到主类"
run_native() {
  env -u MSYS_NO_PATHCONV -u MSYS2_ARG_CONV_EXCL "$@"
}

# 本地路径转 Windows 可用形式（C:/Users/...）：Windows OpenSSH 的 scp 不认 /e/... 与 /tmp/...
to_winpath() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1"
  else
    printf '%s' "$1"
  fi
}

# 取 HTTP 状态码（跨平台安全）
# 不要写 `curl -o /dev/null`：本脚本 export MSYS_NO_PATHCONV=1 后，
# Windows 原生 curl.exe 会把 /dev/null 当相对路径 \dev\null，写文件失败返回 23，
# 若再配 `|| echo 000` 就会拼成 "200000" 这种假失败。
http_code() {
  local out code
  out="$(curl -s --max-time 15 -w $'\n%{http_code}' "$@" 2>/dev/null || true)"
  code="${out##*$'\n'}"
  case "${code}" in
    [0-9][0-9][0-9]) printf '%s' "${code}" ;;
    *) printf '000' ;;
  esac
}

# ---------------- 工具检查 ----------------
for c in ssh scp tar; do command -v "$c" >/dev/null || die "缺少命令: $c"; done

TS="$(date +%Y%m%d%H%M%S)"
TMP_ENV="/tmp/rilapay_env_${TS}.tmp"
TMP_TAR="/tmp/rilapay_deploy_${TS}.tar.gz"

cleanup_local() { rm -f "${TMP_ENV}" "${TMP_TAR}"; }
trap cleanup_local EXIT

# ---------------- SSH 连通性 ----------------
# 认证失败时区分"网络不通"与"公钥未授权"，并给出可直接粘贴的修复命令
ssh_diagnose() {
  local diag methods
  diag="$(ssh "${SSH_OPTS[@]}" -o ConnectTimeout=8 -v "${REMOTE}" 'true' 2>&1 || true)"

  if ! printf '%s' "${diag}" | grep -q "Connection established"; then
    if printf '%s' "${diag}" | grep -qi "Connection refused"; then
      warn "22 端口拒绝连接：服务器 sshd 未监听或被防火墙 REJECT。"
    elif printf '%s' "${diag}" | grep -qi "timed out\|Operation timed out"; then
      warn "22 端口连接超时：多半是安全组未放行 22。"
    else
      warn "无法建立 TCP 连接。"
    fi
    warn "  1) 腾讯云安全组入站是否放行 22"
    warn "  2) 服务器上确认：ss -lntp | grep ':22'"
    return
  fi

  methods="$(printf '%s' "${diag}" | grep -o "Authentications that can continue: .*" | tail -n1 || true)"
  warn "22 端口可达，但认证未通过。服务器接受的方式：${methods:-未知}"

  if printf '%s' "${diag}" | grep -q "Authentications that can continue:.*password"; then
    warn "本机公钥未被服务器授权，但服务器允许密码登录。执行下面这条，输一次 ${SERVER_USER} 密码："
    printf '\n    ssh-copy-id -i %s.pub %s\n\n' "${SSH_KEY_HINT}" "${REMOTE}"
    warn "没有 ssh-copy-id 时用这条等价命令："
    printf '\n    cat %s.pub | ssh %s "mkdir -p ~/.ssh && chmod 700 ~/.ssh && cat >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"\n\n' \
      "${SSH_KEY_HINT}" "${REMOTE}"
  else
    warn "服务器只允许公钥认证，且本机这把未在 authorized_keys 中。两条路："
    warn "  A. 若你有其它已授权的密钥，用它登录后追加本机公钥："
    printf '\n    ssh-copy-id -i %s.pub %s\n\n' "${SSH_KEY_HINT}" "${REMOTE}"
    warn "  B. 腾讯云控制台 → WebShell 登录，把下面这行追加到 /root/.ssh/authorized_keys："
    if [[ -f "${SSH_KEY_HINT}.pub" ]]; then
      printf '\n    %s\n\n' "$(cat "${SSH_KEY_HINT}.pub")"
    fi
  fi
  warn "修好后验证：ssh -o BatchMode=yes ${REMOTE} hostname"
}

log "[0/5] 测试 SSH 连通性 (${REMOTE}) ..."
if ! ssh "${SSH_OPTS[@]}" "${REMOTE}" "echo ok" >/dev/null 2>&1; then
  ssh_diagnose
  die "SSH 不可用，无法继续"
fi
log "SSH 连通，远程主机: $(ssh "${SSH_OPTS[@]}" "${REMOTE}" 'hostname')"

# ---------------- 状态查看 ----------------
if [[ "${MODE}" == "status" ]]; then
  log "查看远程服务状态 ..."
  ssh "${SSH_OPTS[@]}" "${REMOTE}" "bash -s" -- "${REMOTE_ROOT}" "${APP_PORT}" "${SERVICE_NAME}" "${DOMAIN}" <<'REMOTE_EOF'
set -uo pipefail
APP_ROOT="$1"; PORT="$2"; SVC="$3"; DOMAIN="$4"
# 以 rilapay 登录时用受限 sudo 白名单执行少量特权只读命令
priv() { if [ "$(id -u)" -eq 0 ]; then "$@"; else sudo -n "$@"; fi; }

# /v1/** 被 ApiSecurityFilter 保护：必须带秒级 X-Timestamp + 唯一 X-Nonce
api_get() {
  local path="$1" port="$2"
  curl -s --max-time 8 \
    -H "X-Timestamp: $(date +%s)" \
    -H "X-Nonce: $(date +%s%N)-$RANDOM" \
    "http://127.0.0.1:${port}${path}" 2>/dev/null
}

echo "===== systemd 服务状态 ====="
systemctl status "${SVC}.service" --no-pager -l 2>/dev/null | head -n 18
echo
echo "===== 当前运行版本 ====="
readlink -f "${APP_ROOT}/current/rilapay-backend.jar" 2>/dev/null || echo "(未部署)"
echo
echo "===== 最近发布版本（新->旧） ====="
ls -1t "${APP_ROOT}/releases"/*.jar 2>/dev/null | head -n 10 || echo "(无)"
echo
echo "===== 本机存活探针 ====="
curl -s -o /dev/null -w "GET http://127.0.0.1:${PORT}/healthz -> %{http_code}\n" \
  --max-time 6 "http://127.0.0.1:${PORT}/healthz" 2>/dev/null || echo "(不通)"
echo
echo "===== 渠道模式 ====="
# /v1/** 需要秒级 X-Timestamp + 一次性 X-Nonce（nonce 落库去重），裸 curl 会 401
api_get "/v1/capabilities" "${PORT}" || echo "(取不到)"
echo
echo "===== HTTPS 证书 ====="
echo | timeout 8 openssl s_client -connect "127.0.0.1:443" -servername "${DOMAIN}" 2>/dev/null \
  | openssl x509 -noout -subject -issuer -dates 2>/dev/null || echo "(443 无有效证书)"
echo
echo "===== Nginx 配置 ====="
priv nginx -t 2>&1 || true
echo
echo "===== 磁盘与内存 ====="
df -h "${APP_ROOT}" | tail -n 1
free -m | head -n 2
REMOTE_EOF
  exit 0
fi

# ---------------- 回滚 ----------------
if [[ "${MODE}" == "rollback" ]]; then
  log "回滚后端版本（目标: ${ARG_VALUE:-上一可用版本}）..."
  ssh "${SSH_OPTS[@]}" "${REMOTE}" "bash -s" -- "${REMOTE_ROOT}" "${APP_PORT}" "${SERVICE_NAME}" "${ARG_VALUE}" <<'REMOTE_EOF'
set -euo pipefail
APP_ROOT="$1"; PORT="$2"; SVC="$3"; TARGET_TS="$4"
JAR_NAME="rilapay-backend.jar"
priv() { if [ "$(id -u)" -eq 0 ]; then "$@"; else sudo -n "$@"; fi; }

CURRENT="$(readlink -f "${APP_ROOT}/current/${JAR_NAME}" 2>/dev/null || true)"

if [[ -n "${TARGET_TS}" ]]; then
  TARGET="${APP_ROOT}/releases/rilapay-backend-${TARGET_TS}.jar"
  if [[ ! -f "${TARGET}" ]]; then
    echo "指定的版本不存在: ${TARGET}" >&2
    echo "可用版本:" >&2
    ls -1t "${APP_ROOT}"/releases/*.jar 2>/dev/null | head -n 10 >&2 || true
    exit 1
  fi
else
  TARGET="$(ls -1t "${APP_ROOT}"/releases/*.jar 2>/dev/null | sed -n '2p' || true)"
  if [[ -z "${TARGET}" ]]; then
    echo "只有一个版本，无法回滚" >&2
    ls -1t "${APP_ROOT}"/releases/*.jar 2>/dev/null | head -n 10 >&2 || true
    exit 1
  fi
fi

echo "当前版本: ${CURRENT:-（无）}"
echo "回滚目标: ${TARGET}"

ln -sfn "${TARGET}" "${APP_ROOT}/current/${JAR_NAME}"
priv systemctl restart "${SVC}"

READY=0
for _ in $(seq 1 45); do
  if curl -fsS --max-time 3 "http://127.0.0.1:${PORT}/healthz" >/dev/null 2>&1; then
    READY=1
    break
  fi
  sleep 1
done

if [[ "${READY}" != "1" ]]; then
  echo "!!! 回滚后健康检查失败，恢复原版本 ${CURRENT}" >&2
  if [[ -n "${CURRENT}" && -f "${CURRENT}" ]]; then
    ln -sfn "${CURRENT}" "${APP_ROOT}/current/${JAR_NAME}"
    priv systemctl restart "${SVC}" || true
  fi
  tail -n 50 "${APP_ROOT}/logs/server.log" >&2 || true
  exit 1
fi
echo "已回滚并就绪: ${TARGET}"
REMOTE_EOF
  log "回滚完成"
  exit 0
fi

# ---------------- 线上自检 ----------------
if [[ "${MODE}" == "preflight" ]]; then
  # 直接执行本地最新版：不走服务器上的旧副本，避免"改了本地却跑到旧脚本"
  [[ -f "${SCRIPT_DIR}/preflight.sh" ]] || die "缺少 ${SCRIPT_DIR}/preflight.sh"
  log "在服务器上执行本地最新版 preflight.sh ..."
  ssh "${SSH_OPTS[@]}" "${REMOTE}" 'sed "s/\r$//" | bash -s' < "${SCRIPT_DIR}/preflight.sh"
  exit 0
fi

# ---------------- 首次初始化 ----------------
if [[ "${MODE}" == "bootstrap" ]]; then
  log "[1/4] 打包并上传 deploy/ 目录 ..."
  # 排除本机私有的 env.deploy.sh（含 SSH 密钥路径），避免上传到服务器
  run_native tar -czf "${TMP_TAR}" --exclude='./tencent/env.deploy.sh' -C "${DEPLOY_DIR}" .
  ssh "${SSH_OPTS[@]}" "${REMOTE}" "mkdir -p '${REMOTE_ROOT}/scripts/deploy'"
  scp "${SCP_OPTS[@]}" "$(to_winpath "${TMP_TAR}")" "${REMOTE}:/tmp/rilapay_deploy_${TS}.tar.gz"

  log "[2/4] 解压部署件 ..."
  ssh "${SSH_OPTS[@]}" "${REMOTE}" "bash -s" -- "${REMOTE_ROOT}" "${TS}" <<'REMOTE_EOF'
set -euo pipefail
APP_ROOT="$1"; TS="$2"
tar -xzf "/tmp/rilapay_deploy_${TS}.tar.gz" -C "${APP_ROOT}/scripts/deploy"
rm -f "/tmp/rilapay_deploy_${TS}.tar.gz"
# 兜底：本机私有配置即使被打包也不留在服务器上
rm -f "${APP_ROOT}/scripts/deploy/tencent/env.deploy.sh"
chmod +x "${APP_ROOT}/scripts/deploy/tencent"/*.sh 2>/dev/null || true
echo "部署件已就位: ${APP_ROOT}/scripts/deploy"
ls -1 "${APP_ROOT}/scripts/deploy/tencent" | sed 's/^/  /'
REMOTE_EOF

  log "[3/4] 安装基础环境（JDK17 / Nginx / lego / systemd / 站点）..."
  ssh "${SSH_OPTS[@]}" "${REMOTE}" "bash -s" -- "${REMOTE_ROOT}" <<'REMOTE_EOF'
set -euo pipefail
APP_ROOT="$1"
cd "${APP_ROOT}/scripts/deploy/tencent"
sed -i 's/\r$//' ./*.sh
bash install_rilapay.sh
REMOTE_EOF
  log "基础环境就绪"

  log "[4/4] 签发 HTTPS 证书（TLS-ALPN-01，会短暂停 nginx）..."
  set +e
  ssh "${SSH_OPTS[@]}" "${REMOTE}" "bash -s" -- "${REMOTE_ROOT}" "${CERT_EMAIL}" <<'REMOTE_EOF'
set -euo pipefail
APP_ROOT="$1"; EMAIL="$2"
cd "${APP_ROOT}/scripts/deploy/tencent"
sed -i 's/\r$//' enable_https_rilapay.sh
if [[ -n "${EMAIL}" ]]; then
  CERT_EMAIL="${EMAIL}" bash enable_https_rilapay.sh
else
  bash enable_https_rilapay.sh
fi
REMOTE_EOF
  RC=$?
  set -e
  if [[ "${RC}" -ne 0 ]]; then
    warn "证书签发失败。常见原因："
    warn "  1) 腾讯云安全组未放行 443"
    warn "  2) ${DOMAIN} 未解析到 ${SERVER_IP}（dig +short ${DOMAIN}）"
    warn "  3) Let's Encrypt 频率限制，等 1 小时后重试"
    die "HTTPS 未启用，公网回调收不到，先解决证书"
  fi

  cat <<EOF

$(printf '\033[0;32m[deploy]\033[0m') 初始化完成：https://${DOMAIN}/

  接下来（按顺序）：
    1. 填商户参数：vim ${REMOTE_ROOT}/config/rilapay.env
    2. 放 4 个 pem 到 ${REMOTE_ROOT}/config/certs/
       apiclient_key.pem / wechatpay_pub_key.pem / alipay_app_private_key.pem / alipay_public_key.pem
    3. 本地同步配置并发布：bash deploy.sh --sync-config --full
    4. 线上自检：bash deploy.sh --preflight
EOF
  exit 0
fi

# ---------------- 配置同步（--config-only 或 --sync-config） ----------------
sync_config() {
  local src_env="${REPO_ROOT}/backend/config/rilapay.env"
  local cert_dir="${REPO_ROOT}/backend/config/certs"
  [[ -f "${src_env}" ]] || die "本地缺少 ${src_env}（先从 backend/config/rilapay.env.example 复制并填写）"

  log "同步运行配置与证书 ..."
  # 相对证书路径在生产必须是绝对路径；所有 URL 的域名统一成本次部署域名
  sed -E \
    -e "s|^([A-Z0-9_]*_PATH)=config/certs/|\1=${REMOTE_ROOT}/config/certs/|" \
    -e "/^(RILAPAY_PUBLIC_BASE_URL|WECHAT_NOTIFY_URL|ALIPAY_NOTIFY_URL|WECHAT_H5_DOMAIN|ALIPAY_WAP_RETURN_URL)=/ s|https://[^/[:space:]]+|https://${DOMAIN}|" \
    "${src_env}" > "${TMP_ENV}"

  ssh "${SSH_OPTS[@]}" "${REMOTE}" "mkdir -p '${REMOTE_ROOT}/config/certs'"
  scp "${SCP_OPTS[@]}" -q "$(to_winpath "${TMP_ENV}")" "${REMOTE}:${REMOTE_ROOT}/config/rilapay.env"
  log "  rilapay.env 已上传（证书路径已改写为 ${REMOTE_ROOT}/config/certs/，域名统一为 ${DOMAIN}）"

  if [[ -d "${cert_dir}" ]]; then
    local count=0
    for p in "${cert_dir}"/*.pem; do
      [[ -e "${p}" ]] || continue
      scp "${SCP_OPTS[@]}" -q "$(to_winpath "${p}")" "${REMOTE}:${REMOTE_ROOT}/config/certs/$(basename "${p}")" \
        || die "证书上传失败：$(basename "${p}")"
      log "  证书已上传：$(basename "${p}")"
      count=$((count + 1))
    done
    if [[ "${count}" -eq 0 ]]; then
      warn "  ${cert_dir} 下没有 .pem，跳过证书同步"
    fi
  else
    warn "  本地 ${cert_dir} 不存在，跳过证书同步"
  fi

  ssh "${SSH_OPTS[@]}" "${REMOTE}" "chmod 700 '${REMOTE_ROOT}/config' '${REMOTE_ROOT}/config/certs' 2>/dev/null; chmod 600 '${REMOTE_ROOT}/config/rilapay.env' 2>/dev/null; chmod 600 ${REMOTE_ROOT}/config/certs/*.pem 2>/dev/null; echo \"  certs 文件数: \$(ls -1 ${REMOTE_ROOT}/config/certs 2>/dev/null | wc -l)\""
  log "配置已同步"
}

# ---------------- Nginx 同步（--nginx-only 或 --sync-nginx） ----------------
sync_nginx() {
  local conf="${DEPLOY_DIR}/nginx/${DOMAIN}.conf"
  [[ -f "${conf}" ]] || die "找不到 Nginx 配置：${conf}"
  log "同步 Nginx 配置 ..."
  scp "${SCP_OPTS[@]}" -q "$(to_winpath "${conf}")" "${REMOTE}:/etc/nginx/sites-available/${DOMAIN}"
  ssh "${SSH_OPTS[@]}" "${REMOTE}" "bash -s" -- "${DOMAIN}" <<'REMOTE_EOF'
set -euo pipefail
DOMAIN="$1"
ln -sfn "/etc/nginx/sites-available/${DOMAIN}" "/etc/nginx/sites-enabled/${DOMAIN}"
rm -f /etc/nginx/sites-enabled/default
nginx -t
systemctl reload nginx
echo "Nginx 已校验并热重载"
REMOTE_EOF
  log "Nginx 已更新"
}

if [[ "${MODE}" == "config" ]]; then
  sync_config
  exit 0
fi
if [[ "${MODE}" == "nginx" ]]; then
  sync_nginx
  exit 0
fi

# ---------------- 发布流程（full） ----------------
if [[ "${SYNC_CONFIG}" == "1" ]]; then
  sync_config
fi

log "[1/5] 本地构建 Spring Boot Fat JAR ..."
JAR_PATH="${BACKEND_DIR}/target/rilapay-backend-0.1.0.jar"
if [[ "${SKIP_BUILD}" == "1" ]]; then
  [[ -f "${JAR_PATH}" ]] || die "指定 --skip-build 但 ${JAR_PATH} 不存在"
  warn "  跳过构建，复用已有 JAR"
else
  # shellcheck disable=SC2086
  ( cd "${BACKEND_DIR}" && run_native mvn ${MVN_ARGS} package )
  [[ -f "${JAR_PATH}" ]] || die "未找到构建产物 ${JAR_PATH}"
fi
JAR_MB="$(awk -v b="$(wc -c < "${JAR_PATH}")" 'BEGIN{printf "%.1f", b/1048576}')"
log "  jar 就绪：${JAR_MB} MB  $(basename "${JAR_PATH}")"

log "[2/5] 上传到 ${REMOTE}:${REMOTE_ROOT}/releases/rilapay-backend-${TS}.jar ..."
ssh "${SSH_OPTS[@]}" "${REMOTE}" "mkdir -p '${REMOTE_ROOT}/releases' '${REMOTE_ROOT}/logs' '${REMOTE_ROOT}/data' '${REMOTE_ROOT}/current'"
scp "${SCP_OPTS[@]}" -q "$(to_winpath "${JAR_PATH}")" "${REMOTE}:${REMOTE_ROOT}/releases/rilapay-backend-${TS}.jar"
log "  上传完成"

log "[3/5] 远端原子切换 + 健康检查（失败自动回滚）..."
ssh "${SSH_OPTS[@]}" "${REMOTE}" "bash -s" -- \
  "${REMOTE_ROOT}" "${TS}" "${APP_PORT}" "${SERVICE_NAME}" "${KEEP_RELEASES}" <<'REMOTE_EOF'
set -euo pipefail
APP_ROOT="$1"; TS="$2"; PORT="$3"; SVC="$4"; KEEP="$5"
JAR_NAME="rilapay-backend.jar"
priv() { if [ "$(id -u)" -eq 0 ]; then "$@"; else sudo -n "$@"; fi; }

PREV="$(readlink -f "${APP_ROOT}/current/${JAR_NAME}" 2>/dev/null || true)"
NEW="${APP_ROOT}/releases/rilapay-backend-${TS}.jar"
[[ -f "${NEW}" ]] || { echo "上传的 JAR 不存在: ${NEW}" >&2; exit 1; }

ln -sfn "${NEW}" "${APP_ROOT}/current/${JAR_NAME}"
priv systemctl restart "${SVC}"

READY=0
for _ in $(seq 1 45); do
  if curl -fsS --max-time 3 "http://127.0.0.1:${PORT}/healthz" >/dev/null 2>&1; then
    READY=1
    break
  fi
  sleep 1
done

if [[ "${READY}" != "1" ]]; then
  echo "!!! 健康检查超时，${APP_ROOT}/logs/server.log 最后 50 行：" >&2
  tail -n 50 "${APP_ROOT}/logs/server.log" >&2 || true
  if [[ -n "${PREV}" && -f "${PREV}" ]]; then
    echo "!!! 自动回滚至上一可用版本: ${PREV}" >&2
    ln -sfn "${PREV}" "${APP_ROOT}/current/${JAR_NAME}"
    priv systemctl restart "${SVC}" || true
  fi
  exit 1
fi

# 仅保留最近 KEEP 个版本
ls -1t "${APP_ROOT}"/releases/*.jar 2>/dev/null | tail -n +$((KEEP + 1)) | xargs -r rm -f
echo "服务已就绪 (127.0.0.1:${PORT}/healthz 200)，当前版本: $(basename "${NEW}")"
REMOTE_EOF
log "  切换完成"

if [[ "${SYNC_NGINX}" == "1" ]]; then
  sync_nginx
fi

log "[4/5] 渠道模式确认 ..."
CAPS_INNER="$(ssh "${SSH_OPTS[@]}" "${REMOTE}" "curl -s --max-time 8 -H \"X-Timestamp: \$(date +%s)\" -H \"X-Nonce: \$(date +%s%N)-${TS}\" 'http://127.0.0.1:${APP_PORT}/v1/capabilities'" || true)"
printf '  %s\n' "${CAPS_INNER}" | head -n 12
if printf '%s' "${CAPS_INNER}" | grep -Eq '"mode"[[:space:]]*:[[:space:]]*"MOCK"'; then
  printf '\n'
  warn "!! 检测到 MOCK 渠道：当前不会产生真实资金 !!"
  warn "!! 看上面 reasonMessage 缺了什么，补完 config/rilapay.env 后 bash deploy.sh --sync-config --full"
fi
if printf '%s' "${CAPS_INNER}" | grep -Eq '"mode"[[:space:]]*:[[:space:]]*"SANDBOX"'; then
  printf '\n'
  warn "== 当前为支付宝官方沙箱：接口与回调真实，但资金虚拟，不会进入对公账户 =="
  warn "== 沙箱支付/退款验证完成后，把 ALIPAY_SANDBOX 改为 false 再发布才算真实收款 =="
fi

log "[5/5] 公网端到端验收 (https://${DOMAIN}) ..."
PUB_HEALTH="$(http_code "https://${DOMAIN}/healthz")"
if [[ "${PUB_HEALTH}" == "200" ]]; then
  log "  GET https://${DOMAIN}/healthz -> 200 OK（公网 TLS + Nginx + 后端全链路通）"
else
  warn "  GET https://${DOMAIN}/healthz -> HTTP ${PUB_HEALTH}"
fi
PUB_TS="$(date +%s)"
PUB_NONCE="pub-${TS}-$$"
PUB_CODE="$(http_code -H "X-Timestamp: ${PUB_TS}" -H "X-Nonce: ${PUB_NONCE}" \
  "https://${DOMAIN}/v1/capabilities")"
if [[ "${PUB_CODE}" == "200" ]]; then
  log "  GET https://${DOMAIN}/v1/capabilities -> 200 OK"
  PUB_CAPS="$(curl -s --max-time 15 \
    -H "X-Timestamp: $(date +%s)" -H "X-Nonce: pub2-${TS}-$$" \
    "https://${DOMAIN}/v1/capabilities" || true)"
  if printf '%s' "${PUB_CAPS}" | grep -Eq '"mode"[[:space:]]*:[[:space:]]*"MOCK"'; then
    warn "  公网渠道仍含 MOCK，属配置未填完"
  fi
else
  warn "  GET https://${DOMAIN}/v1/capabilities -> HTTP ${PUB_CODE}"
  warn "  公网不通通常是证书或 Nginx 未就绪：先 bash deploy.sh --bootstrap"
fi

NOTIFY_CODE="$(http_code -X POST \
  -H 'Content-Type: application/json' -d '{}' \
  "https://${DOMAIN}/v1/notify/wechat")"
if [[ "${NOTIFY_CODE}" == "000" ]]; then
  warn "  回调入口 https://${DOMAIN}/v1/notify/wechat 不可达（TLS 未就绪？）"
else
  log "  POST https://${DOMAIN}/v1/notify/wechat -> HTTP ${NOTIFY_CODE}（4xx 属正常，说明已进应用）"
fi

cat <<EOF

$(printf '\033[0;32m[deploy]\033[0m') Rilapay 发布完成！
  版本      : ${TS}
  公网入口  : https://${DOMAIN}/
  渠道状态  : https://${DOMAIN}/v1/capabilities
  回调地址  : https://${DOMAIN}/v1/notify/wechat
              https://${DOMAIN}/v1/notify/alipay

  查看状态: bash deploy.sh --status
  线上自检: bash deploy.sh --preflight
  回滚版本: bash deploy.sh --rollback [时间戳]
  只同步配置: bash deploy.sh --config-only
EOF
