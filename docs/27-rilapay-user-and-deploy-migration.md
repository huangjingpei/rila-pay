# 部署用户 `rilapay` 与服务器权限迁移记录

> 日期：2026-12-16　服务器：1.15.51.79（VM-4-4-ubuntu）　域名：rilapay.graddu.com
> 目标：应用与日常部署都不再使用 `root`；`root` 仅保留给首次初始化、证书签发、Nginx 配置等系统级操作。
> 适用脚本：`backend/deploy/tencent/{deploy.sh,deploy_rilapay.ps1,install_rilapay.sh,preflight.sh,rilapay.service}`

## 1. 改完之后的职责划分

| 身份 | 用途 | 权限 |
|---|---|---|
| `root` | 首次装机（`--bootstrap`）、签发/续期 HTTPS 证书、改 Nginx 配置、应急控制台 | 完整权限；SSH **只能密钥登录**（`PermitRootLogin prohibit-password`），不能用密码登录 |
| `rilapay` | 应用运行用户 + 日常部署用户（`--full` / `--rollback` / `--status` / `--preflight` / `--config-only`） | 仅拥有 `/opt/rilapay` 下应用目录；sudo 只放行 3 条固定命令 |

`rilapay` 的登录密码已按你给的口令通过 `chpasswd` 写入服务器（**明文不写进本文与代码仓库**）。
登录方式：原有的 SSH 公钥已复制给 `rilapay`，免密部署继续可用；密码可用于临时 `ssh rilapay@1.15.51.79`。

## 2. 服务器上实际做的变更

### 2.1 账号与密钥
- 新建用户：`useradd -m -s /bin/bash rilapay`，家目录 `/home/rilapay`（750）。
- 复制 `/root/.ssh/authorized_keys` → `/home/rilapay/.ssh/authorized_keys`（700/600，属主 `rilapay`），保证原部署机免密可用。
- 密码登录保持可用（`PasswordAuthentication yes`），但 root 密码登录已关闭。

### 2.2 目录归属与权限

| 路径 | 归属 | 权限 | 说明 |
|---|---|---|---|
| `/opt/rilapay` | `root:rilapay` | `750` | 顶层不可被 `rilapay` 改写 |
| `/opt/rilapay/current`、`releases` | `rilapay:rilapay` | `755` | 部署上传 / 版本切换 |
| `/opt/rilapay/config` | `rilapay:rilapay` | `700` | 含真实配置 |
| `/opt/rilapay/config/rilapay.env` | `rilapay:rilapay` | `600` | 商户密钥环境变量 |
| `/opt/rilapay/config/certs` | `rilapay:rilapay` | `700` | 支付宝/微信业务密钥目录 |
| `/opt/rilapay/config/certs/*.pem` | `rilapay:rilapay` | `600` | 应用私钥、平台公钥 |
| `/opt/rilapay/data` | `rilapay:rilapay` | `750` | H2 数据文件、对账单 |
| `/opt/rilapay/logs` | `rilapay:rilapay` | `750` | 运行日志 |
| `/opt/rilapay/scripts` | `root:root` | `755` | 脚本只读，`rilapay` 不能改 |
| `/opt/rilapay/certs` | `root:root` | `700` | ACME TLS 证书与私钥，与应用隔离 |

这样即使应用进程被攻破，攻击者拿不到 TLS 私钥、不能改启动脚本，也不能往 `/opt/rilapay` 以外写文件。

### 2.3 systemd 单元（`rilapay.service`）
- `User=rilapay`、`Group=rilapay`。
- 沙箱加固：`NoNewPrivileges=true`、`PrivateTmp=true`、`ProtectSystem=strict`、`ProtectHome=true`、`ReadWritePaths=/opt/rilapay/data /opt/rilapay/logs`、`ProtectKernelTunables/Modules/Logs=true`、`ProtectControlGroups=true`、`RestrictSUIDSGID=true`、`LockPersonality=true`、`CapabilityBoundingSet=`、`AmbientCapabilities=`。
- 实测 `systemctl show rilapay`：`User=rilapay`、`NoNewPrivileges=yes`、`ProtectSystem=strict`、`PrivateTmp=yes`、`ProtectHome=yes`。

### 2.4 sudo 最小权限（`/etc/sudoers.d/rilapay`，440，`visudo -cf` 通过）
```
rilapay ALL=(root) NOPASSWD: /usr/bin/systemctl restart rilapay, /usr/bin/systemctl start rilapay, /usr/sbin/nginx -t
```
- 只允许重启/启动 `rilapay` 服务、做 `nginx -t` 只读校验。
- 实测 `sudo -n id` 被拒绝（`sudo: I'm sorry rilapay. I'm afraid I can't do that`），不是通用 sudo。
- 因此 `rilapay` 即使密码泄露，也不能借此直接拿到 root shell（不能 `sudo su`、不能改 systemd/nginx/sudoers）。

### 2.5 SSH 加固（`/etc/ssh/sshd_config.d/60-rilapay-hardening.conf`）
```
PermitRootLogin prohibit-password
MaxAuthTries 4
X11Forwarding no
```
生效值（`sshd -T`）：`permitrootlogin prohibit-password`、`maxauthtries 4`、`x11forwarding no`、`passwordauthentication yes`。
root 仍可用密钥登录做初始化/应急；root 密码已被禁止用于 SSH。建议尽快把 `rilapay` 口令换强（`passwd rilapay`，或仅保留密钥登录），密码认证开启时注意防暴破。

### 2.6 应用只监听回环
在 `rilapay.env` 增加 `SERVER_ADDRESS=127.0.0.1` 并同步到本地 `backend/config/rilapay.env`、`env.rilapay.example`。
实测：`ss -lntp | grep 8080` 只监听 `127.0.0.1:8080`；从公网直连 `http://1.15.51.79:8080/healthz` 无响应，只能通过 `https://rilapay.graddu.com`（Nginx）访问。

## 3. 部署脚本适配点

| 文件 | 改动 |
|---|---|
| `deploy.sh` | 默认 `SERVER_USER=rilapay`；远端重启改用 `priv systemctl restart rilapay`（非 root 时自动 `sudo -n`）；`--status` 的 `nginx -t` 走 `sudo -n`；`--sync-config` 改为由 `rilapay` 直接上传并设置 700/600；`--bootstrap` / `--nginx-only` / `--sync-nginx` 检测到非 root 时直接报错并提示改回 root |
| `deploy_rilapay.ps1` | 默认 `-ServerUser "rilapay"`；重启命令改为 `sudo -n systemctl restart rilapay`；`-Bootstrap`/`-SyncNginx` 强制要求 `-ServerUser root` |
| `install_rilapay.sh` | 新增：创建 `rilapay` 用户、复制 root 公钥、目录 `chown/chmod`、安装 sudoers 白名单、安装 SSH 加固片段并校验后重载、systemd 单元改为非 root 运行；不写死密码（首次装机后 `passwd rilapay`） |
| `preflight.sh` | 新增「运行身份与权限」检查（systemd User、java 进程用户、env 归属/权限、certs 目录）；`nginx -t` 走 `sudo -n`；证书检查改为判断软链存在（避免 `rilapay` 读不到 root 700 目录产生误报） |
| `env.deploy.sh.example` | `SERVER_USER="rilapay"`，注明 bootstrap/nginx 需 root |
| `env.rilapay.example` | 增加 `SERVER_ADDRESS=127.0.0.1` |

约定：**日常只跑 `deploy.sh`；`--bootstrap`、`--nginx-only/--sync-nginx` 临时把 `env.deploy.sh` 的 `SERVER_USER` 改为 `root` 执行，或直接用腾讯云控制台/root 密钥操作。**

## 4. 日常命令

```bash
cd backend/deploy/tencent

# 发布（默认以 rilapay 登录，受限 sudo 重启服务）
bash deploy.sh --full
bash deploy.sh --sync-config --full

# 查看状态 / 线上自检 / 回滚 / 只同步配置（都不需要 root）
bash deploy.sh --status
bash deploy.sh --preflight
bash deploy.sh --rollback [时间戳]
bash deploy.sh --config-only

# 手工登录（密码或密钥）
ssh rilapay@1.15.51.79
# 手工重启
sudo -n systemctl restart rilapay
```

手动放置证书文件时要保证属主：`chown rilapay:rilapay /opt/rilapay/config/certs/*.pem && chmod 600 ...`；用 `deploy.sh --config-only` 上传则自动满足。

## 5. 实测验收记录（2026-12-16）

- 服务进程：`ps` 显示 `rilapay 2871687 /usr/bin/java ... /opt/rilapay/current/rilapay-backend.jar`；`systemctl is-active rilapay` 为 `active`。
- 本机与公网：`http://127.0.0.1:8080/healthz -> 200`、`https://rilapay.graddu.com/healthz -> 200`、`/v1/capabilities` 正常返回 `ALIPAY=SANDBOX / WECHAT=MOCK`。
- 以 `rilapay` 登录执行 `bash deploy.sh --skip-build` 成功：上传至 `/opt/rilapay/releases/rilapay-backend-20261216074840.jar`，通过白名单 `sudo -n systemctl restart rilapay` 重启，本机与公网验收全过。
- `bash deploy.sh --config-only` 以 `rilapay` 同步配置与 3 个 pem 成功，归属保持 `rilapay:rilapay 600`。
- `bash deploy.sh --preflight`：运行身份、权限、服务、Nginx、证书、回调探活全部 `[OK]`；仅剩 6 项微信未配置（`WECHAT_MCH_ID` 等，属当前未接入微信真实商户的正常状态）。
- 权限核对：`/opt/rilapay/scripts` 为 `root:root 755`、`/opt/rilapay/certs` 为 `root:root 700`、`/opt/rilapay/config` 为 `rilapay:rilapay 700`、`rilapay.env` 与 pem 为 `rilapay:rilapay 600`。

## 6. 注意事项与回滚

- 密码安全：`rilapay` 的密码只用于登录；请勿写入脚本/仓库。建议之后执行 `passwd rilapay` 换成高强度口令，或关闭全局密码认证仅保留公钥（届时需先确保公钥已就绪）。
- 该账号的 sudo 是无密码的，但仅限 3 条固定命令；若修改服务名（`SERVICE_NAME`），必须同步更新 `/etc/sudoers.d/rilapay`，否则部署重启会失败。
- 若需回退到 root 运行（不推荐）：把 `rilapay.service` 的 `User/Group` 改回 `root` 并在服务器 `systemctl daemon-reload && systemctl restart rilapay`；同时将 `env.deploy.sh` 的 `SERVER_USER` 改为 `root`。
- 脚本改动均属于部署层，**不影响支付业务代码**；本次未改任何 Java 业务逻辑。
