# Rilapay 生产部署（1.15.51.79 / rilapay.graddu.com）

沿用本目录既有的部署规范（Ubuntu 22.04 + `/opt/<app>` + systemd + Nginx + Let's Encrypt），
只是把 VocalGenie 的那套换成了 rilapay 的域名、端口与目录。

## 0. 拓扑

| 项 | 值 |
|---|---|
| 服务器 | 腾讯云 Ubuntu **26.04 LTS**（`VM-4-4-ubuntu`，内核 7.0） |
| 公网 IP | `1.15.51.79`（内网 `10.0.4.4/22`，NAT 出口 IP 与公网 IP 一致） |
| 域名 | `rilapay.graddu.com`（DNS 在**阿里云** `dns17/dns18.hichina.com`，只有 A 记录、无 AAAA） |

```
微信/支付宝 ──HTTPS 443──> Nginx (rilapay.graddu.com)
                              ├── /v1/notify/*  ──> 127.0.0.1:8080  (支付结果回调，独立日志)
                              ├── /v1/*         ──> 127.0.0.1:8080  (统一支付 API)
                              └── /             ──> 127.0.0.1:8080  (内置 Demo 页)
                                                     ↑
                                          rilapay.service (Spring Boot jar)
                                          /opt/rilapay/{current,config,data,logs}
```

| 项 | 值 |
| --- | --- |
| 应用端口 | `8080`（仅监听回环，不对外） |
| 应用目录 | `/opt/rilapay` |
| 配置/密钥 | `/opt/rilapay/config/rilapay.env`（600）+ `/opt/rilapay/config/certs/*.pem`（600） |
| 数据库 | H2 文件库 `/opt/rilapay/data/rilapay.mv.db` |
| 证书 | Let's Encrypt，`/opt/rilapay/certs`，软链到 `/etc/letsencrypt/live/rilapay.graddu.com/` |
| 存活探针 | `GET /healthz` → `{"status":"UP"}`，**不需要请求头**（见 §1.1） |

## 1. 为什么证书必须用 TLS-ALPN-01

### 1.1 不要用 `/v1/**` 做存活探针

`ApiSecurityFilter` 对 `/v1/**`（`/v1/notify/` 除外）强制校验 **秒级 `X-Timestamp`** + **`X-Nonce`**，
nonce 还会写入 `api_nonce_record` 做唯一索引去重。裸 `curl /v1/capabilities` 一律返回：

```json
{"success":false,"code":"40001","message":"缺少 X-Timestamp / X-Nonce 请求头"}
```

所以探活统一用 `/healthz`（落在 `/v1/` 之外，绕开鉴权与限流），脚本里的写法：

```bash
curl -fsS http://127.0.0.1:8080/healthz          # 存活
curl -s -H "X-Timestamp: $(date +%s)" \
        -H "X-Nonce: probe-$(date +%s%N)" \
        http://127.0.0.1:8080/v1/capabilities     # 渠道模式（必须带头）
```

用 `/v1/capabilities` 判活会导致：健康检查永远等不到 200 → 部署脚本误判失败 → **自动回滚掉好版本**。

### 1.2 证书走 TLS-ALPN-01

实测 `http://rilapay.graddu.com/` 返回 `Empty reply from server`（TCP 通、应用层无响应），
而同机房同备案主体的 `vg.graddu.com` 历史表现完全相同——**80 端口被云备案网关拦截**。
因此 `certbot --nginx`（HTTP-01）必然失败，`enable_https_rilapay.sh` 用 `lego --tls`（TLS-ALPN-01）走 443 校验。

> 顺带要办的：到腾讯云备案控制台确认 `rilapay.graddu.com` 已**接入备案**到 `1.15.51.79`。
> 微信支付签约 Native/H5 时会校验域名备案信息，没接入会被驳回。

## 2. 一次性初始化（在 Windows 上一条命令）

前置：本机已能 `ssh root@1.15.51.79` 免密登录（`ssh-keygen` + `ssh-copy-id`），腾讯云安全组放行 **22 / 80 / 443**。
首次初始化用 root；初始化后日常发布改用低权限用户 `rilapay`（脚本默认已是 `rilapay`，仅白名单 sudo 可重启服务），详见 `docs/27-rilapay-user-and-deploy-migration.md`。

```powershell
cd E:\rilapay\backend\deploy\tencent
.\deploy_rilapay.ps1 -Bootstrap
```

它做四件事：
1. 上传 `deploy/` 整个目录到 `/opt/rilapay/scripts/deploy`
2. 装 JDK17 / Nginx / lego / 工具，建目录，装 `rilapay.service`，生成随机 `event_secret`
3. 装 Nginx 站点配置，摘掉 `sites-enabled/default`
4. 用 TLS-ALPN-01 签发证书、启用 HTTPS、装续期 cron

成功标志：`https://rilapay.graddu.com/v1/capabilities` 能返回 JSON。

## 3. 填商户参数（两条路，选一条）

**路 A：本地填好再推上去（推荐）**

```powershell
# 编辑 E:\rilapay\backend\config\rilapay.env
# 把 4 个 pem 放进 E:\rilapay\backend\config\certs\
cd E:\rilapay\backend\deploy\tencent
.\deploy_rilapay.ps1 -SyncConfig
```

`-SyncConfig` 会自动做两件容易出错的事：
- 把 `config/certs/xxx.pem` 相对路径改写成 `/opt/rilapay/config/certs/xxx.pem` 绝对路径
- 把所有 `https://...` 的域名统一改写成 `-Domain` 指定的域名
- 上传后 `chmod 600`

**路 B：直接在服务器上改**

```bash
vim /opt/rilapay/config/rilapay.env
scp apiclient_key.pem rilapay@1.15.51.79:/opt/rilapay/config/certs/
chmod 600 /opt/rilapay/config/rilapay.env /opt/rilapay/config/certs/*.pem
sudo -n systemctl restart rilapay
# 本地执行线上自检（以 rilapay 登录）
bash deploy.sh --preflight
```

## 4. 发布

两个等价脚本，任选其一。PowerShell 版（Windows 原生）：

```powershell
.\deploy_rilapay.ps1                 # 构建 + 上传 + 原子切换 + 双端健康检查
.\deploy_rilapay.ps1 -SyncConfig     # 先同步 rilapay.env 与 certs/*.pem
.\deploy_rilapay.ps1 -SyncNginx      # 改了 Nginx 配置时
.\deploy_rilapay.ps1 -Rollback       # 回滚到上一个版本
```

bash 版（Linux / macOS / Windows Git Bash 通用，用法与原 VocalGenie `deploy.sh` 一致）：

```bash
bash deploy.sh --bootstrap                  # 首次初始化（装机 + 站点 + 签证书）
bash deploy.sh                              # 全量发布
bash deploy.sh --sync-config --full         # 先同步配置与证书再发布
bash deploy.sh --status                     # 看服务/版本/渠道模式/证书有效期
bash deploy.sh --rollback                   # 回滚到上一版本
bash deploy.sh --rollback 20261215005800    # 回滚到指定时间戳
bash deploy.sh --preflight                  # 线上只读自检
bash deploy.sh --config-only                # 只同步 rilapay.env 与证书
bash deploy.sh --nginx-only                 # 只同步 Nginx 并 reload
bash deploy.sh --skip-build --sync-nginx    # 复用已有 JAR，仅更新 Nginx
```

bash 版首次使用会自动从 `env.deploy.sh.example` 生成 `env.deploy.sh`（SSH 目标、远端路径、端口、
`MVN_ARGS`、`KEEP_RELEASES` 都在里面改），该文件已加入 `.gitignore`，且 `--bootstrap` 上传时会排除。

发布脚本的防线（与本目录既有规范一致）：
1. 构建失败不上传
2. 上传到 `releases/rilapay-backend-<时间戳>.jar`，`current/rilapay-backend.jar` 软链原子切换（保留 5 个版本可回滚）
3. 重启后 45 秒内 `127.0.0.1:8080/v1/capabilities` 未返回 200 → 打印 `server.log` 尾部并**自动回滚**
4. 公网 `https://rilapay.graddu.com/v1/capabilities` 二次探测
5. 若返回里出现 `"mode":"MOCK"` → **红字告警**：不会产生真实资金

## 5. 线上自检（关键一步，别跳）

```bash
bash deploy.sh --preflight            # 本地一条命令，自动找脚本并执行
# 等价于在服务器上：
bash /opt/rilapay/scripts/deploy/tencent/preflight.sh
```

检查项：env 权限、APIv3 密钥长度 32、私钥是否 PKCS8、证书文件是否存在、
`rilapay.service` 是否 active、**是否真的存在 REAL 渠道**、Nginx 语法、
自环 HTTPS、两个 notify 入口是否响应。退出码 = 失败数。

## 6. 常见故障

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `-Bootstrap` 卡在证书 | 443 被安全组拦 / DNS 未生效 | 放行 443；`dig +short rilapay.graddu.com` 应等于 `1.15.51.79` |
| 证书签发报 `unauthorized` | 域名未备案接入 | 腾讯云备案控制台增加接入 |
| 发布后 502 | jar 启动失败（多半是密钥读不到） | `tail -n 80 /opt/rilapay/logs/server.log` |
| 渠道全 MOCK | 缺商户参数 | `preflight.sh` 的 FAIL 列表 |
| 回调不进 | Nginx 没转发或证书链不全 | `curl -X POST https://rilapay.graddu.com/v1/notify/wechat -H 'Content-Type: application/json' -d '{}'` 应返回 4xx 而非超时 |
| 回调全 `NOTIFY_IP_REJECTED` | 白名单配了但 XFF 没透传 | 检查 Nginx `X-Forwarded-For` 行 |

## 7. Vue3 运营控制台

- 地址：`https://rilapay.graddu.com/console/`（由 Spring Boot 直接托管，随 JAR 发布）
- 令牌：`/opt/rilapay/config/rilapay.env` 的 `CONSOLE_ADMIN_TOKEN`（请求头 `X-Console-Token`，未配置则接口 503）
- 前端源码：`console/`；修改后先 `cd console && npm run build`（产物写入 `backend/src/main/resources/static/console/`）再执行本目录 `deploy.sh --sync-config --full`
- 功能与接口清单见 `docs/14-vue-console.md`
