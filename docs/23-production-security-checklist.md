# 生产环境安全配置清单（三项安全配置 + fail-fast 开关）

> 适用范围：`https://rilapay.graddu.com`（`/opt/rilapay/config/rilapay.env`，systemd `rilapay.service`）。
> 对应代码：`config/SecurityStartupCheck.java`、`api/ApiSecurityFilter.java`、`api/CallbackGuard.java`。
> 更新时间：2026-12-16。

## 0. 一句话说明

启动自检会检查 **3 项安全配置**，默认只告警不阻塞；当 `RILAPAY_CHANNEL_MODE=real` 且打开 `RILAPAY_PRODUCTION_HARDENING=true` 后，任一项未达标（或任一渠道不是 `REAL`）都会**拒绝启动**：

| # | 配置项（环境变量） | 默认值 | 生产目标值 | 未配置/危险值时的告警类型 |
|---|---|---|---|---|
| 1 | `RILAPAY_EVENT_SECRET` | `dev-event-secret-change-me` | ≥32 字节随机串（`openssl rand -hex 32`） | `EVENT_SECRET_DEFAULT` |
| 2 | `RILAPAY_NOTIFY_IP_WHITELIST` | 空 | 平台回调 IP / CIDR，逗号分隔 | `NOTIFY_IP_WHITELIST_MISSING` |
| 3 | `RILAPAY_API_SIGNATURE_ENABLED` | `false` | `true` + 配 `RILAPAY_CLIENT_PUBLIC_KEY(_PATH)` | `API_SIGNATURE_DISABLED` |

**汇总开关**：`RILAPAY_PRODUCTION_HARDENING`（默认 `false`）。设为 `true` 后，仅在 `RILAPAY_CHANNEL_MODE=real` 时生效；同时还会要求**所有渠道实际模式为 `REAL`**（支付宝/微信都不能停留在 `SANDBOX`/`MOCK`），否则启动失败并一次性列出全部违规项。

---

## 1. 事件推送密钥 `RILAPAY_EVENT_SECRET`

- [ ] **生成新密钥**（32 字节随机，64 位十六进制）：
  ```bash
  openssl rand -hex 32
  ```
- [ ] **写入** `/opt/rilapay/config/rilapay.env`（systemd `EnvironmentFile` 格式：`KEY=VALUE`，不要 `export`、不要引号、等号两侧无空格）：
  ```ini
  RILAPAY_EVENT_SECRET=<上一步生成的 64 位随机串>
  RILAPAY_EVENT_KEY_ID=k1
  ```
- [ ] **同步业务方验签端**：出站事件用该密钥做 HMAC-SHA256（请求头含 `X-Event-Id` / `X-Event-Type` / `X-Event-Timestamp` / `X-Event-Nonce` / `X-Event-Key-Id` / `X-Event-Signature`）。若 `RILAPAY_EVENT_PUSH_URL` 指向业务方，对方验签密钥要同步改成同一个值；若留空走内置 `/demo/event-sink`，它读同一份配置，无需额外改。
- [ ] **权限**：`chmod 600 /opt/rilapay/config/rilapay.env`。
- [ ] **验收**：重启日志和 `alert_record` 中不再出现 `EVENT_SECRET_DEFAULT`；确认环境文件中没有 `dev-event-secret-change-me`：
  ```bash
  grep -c '^RILAPAY_EVENT_SECRET=dev-event-secret-change-me$' /opt/rilapay/config/rilapay.env   # 期望 0
  ```

## 2. 回调来源 IP 白名单 `RILAPAY_NOTIFY_IP_WHITELIST`

- [ ] **取平台官方回调 IP 段**：从支付宝/微信支付官方文档获取当前出口 IP（平台会调整，上线前和定期复核）。写法支持**精确 IP**（`203.0.113.10`）与 **IPv4 CIDR**（`203.0.113.0/24`），英文逗号分隔，不要加空格或引号。
- [ ] **写入** `rilapay.env`：
  ```ini
  RILAPAY_NOTIFY_IP_WHITELIST=<平台IP或CIDR>,<平台IP或CIDR>
  ```
- [ ] **确认 Nginx 透传来源 IP**：`deploy/nginx/rilapay.graddu.com.conf` 需保留
  `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;`（项目取 `X-Forwarded-For` 第一段，其次 `X-Real-IP`，最后 `remoteAddr`）。
  > 注意：`$proxy_add_x_forwarded_for` 会保留客户端自带 XFF 并把它排在最前，外部可伪造首段；白名单是纵深防御，**回调主防线仍是验签**。若要严格按来源 IP 拦截，可改为 `proxy_set_header X-Forwarded-For $remote_addr;`（本次未改 Nginx）。
- [ ] **验收**：
  - 启动日志出现 `回调IP白名单=[...]`，且不再出现 `NOTIFY_IP_WHITELIST_MISSING` 告警；
  - 白名单外来源请求 `/v1/notify/*` 返回 HTTP 401（业务码 `40001`），并记 `NOTIFY_IP_REJECTED` 告警；平台白名单内来源可正常进入验签。
  - 若回调全部 `NOTIFY_IP_REJECTED`，先查 Nginx 是否透传了 XFF（见 `docs/11` 第 7 节）。

## 3. 调用方请求验签 `RILAPAY_API_SIGNATURE_ENABLED`

- [ ] **准备调用方 RSA 密钥对**（2048 位及以上；**私钥只放调用方/代签服务，绝不进 APK**）：
  ```bash
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out client_private.pem
  openssl pkey -in client_private.pem -pubout -out client_public.pem
  ```
- [ ] **配置公钥（二选一，推荐文件路径）**：
  - 文件路径：`RILAPAY_CLIENT_PUBLIC_KEY_PATH=/opt/rilapay/config/certs/client_public.pem`（上传 PEM，权限可读，路径用绝对路径）；
  - 或内联 PEM / 单行 Base64：`RILAPAY_CLIENT_PUBLIC_KEY=...`（`RILAPAY_CLIENT_PUBLIC_KEY` 非空时优先于路径）。
  公钥需为 X.509 / PEM 格式（`-----BEGIN PUBLIC KEY-----`）；读取失败或开启验签但未配公钥，请求返回 `50002`。
- [ ] **开启开关**：
  ```ini
  RILAPAY_API_SIGNATURE_ENABLED=true
  RILAPAY_CLIENT_PUBLIC_KEY_PATH=/opt/rilapay/config/certs/client_public.pem
  ```
- [ ] **调用方改造必须同步完成**（否则所有 `/v1/**` 非回调接口返回 401）：
  - 请求头：`X-Timestamp`（秒级时间戳，允许偏差 ±300s）、`X-Nonce`（唯一值，落库去重，TTL 300s）、`X-Signature`（Base64 编码的 `SHA256withRSA` 签名）；可选 `Idempotency-Key`。
  - **签名串**（逐行 `\n` 拼接，空 body 也要算 SHA-256 十六进制）：
    ```
    METHOD\n
    PATH[?QUERY]\n
    X-Timestamp\n
    X-Nonce\n
    sha256Hex(body)
    ```
    其中 `PATH[?QUERY]` 为请求路径，有查询串时带上 `?query`（即 `requestURI + "?" + queryString`）。
  - 作用范围：`/v1/**` 且排除 `/v1/notify/**`。`/healthz`、`/api/console/**`（走 `X-Console-Token`）不受此开关影响。
  - **Android 端未就绪前不要开**：当前 App `SIGN_MODE="stub"`（`AppConfig.kt`），开启验签后需先切 `signService` 并配置 `SIGN_SERVICE_URL`（见 `docs/06` B3、`docs/12`）。
- [ ] **验收**：
  - 启动日志出现 `请求验签=开`，`alert_record` 不再出现 `API_SIGNATURE_DISABLED`；
  - 带完整签名头的请求成功；缺失/错误 `X-Signature` 返回 401「缺少 X-Signature」或「请求验签失败」；`/v1/notify/*` 不受影响。

---

## 4. 配套开关与其它生产必配项

- [ ] **渠道全部切到 `REAL`**：`RILAPAY_CHANNEL_MODE=real`，且支付宝 `ALIPAY_SANDBOX=false`、微信商户参数齐全；确认 `/v1/capabilities` 两个渠道都不是 `SANDBOX`/`MOCK`。
- [ ] **打开 fail-fast 开关**（三项 + 渠道都配好后）：
  ```ini
  RILAPAY_PRODUCTION_HARDENING=true
  ```
  此时只要三项安全配置任一不达标、或任一渠道非 `REAL`，服务启动即失败并在日志列出全部违规项（`生产加固（fail-fast）校验失败，拒绝启动，共 N 项：...`）。未配齐前保持 `false`（只告警）。
- [ ] **`CONSOLE_ADMIN_TOKEN`**（控制台必需，未配置则 `/api/console/**` 全部 503）：`openssl rand -hex 24` 生成后写入 `rilapay.env`。
- [ ] 以上变量均写入 `rilapay.env` 后执行：`bash /opt/rilapay/scripts/deploy/tencent/preflight.sh`，再 `systemctl restart rilapay`，最后 `curl -fsS https://rilapay.graddu.com/healthz` 确认 200。

## 5. 验收总表

| 检查点 | 通过标准 |
|---|---|
| 启动日志 | 出现 `启动安全自检完成：生产加固=fail-fast`，且同一行显示渠道均为 `REAL`、回调 IP 白名单非空、请求验签=开 |
| 告警表 | 不再新增 `EVENT_SECRET_DEFAULT` / `NOTIFY_IP_WHITELIST_MISSING` / `API_SIGNATURE_DISABLED` / `CHANNEL_SANDBOX` |
| 服务状态 | `systemctl is-active rilapay` 为 `active`，`/healthz` 返回 200 |
| 回调链路 | 平台回调进入后验签通过；非白名单来源 401 且记 `NOTIFY_IP_REJECTED` |
| fail-fast（可选，建议在测试环境演练） | 临时保留默认密钥/空白名单/关闭验签之一并重启，启动失败且日志列出该项；恢复后启动成功 |

## 6. 回滚

- 任一配置导致启动失败：恢复 `rilapay.env` 备份（或先把 `RILAPAY_PRODUCTION_HARDENING=false` 降级为只告警）后 `systemctl restart rilapay`。
- 开启请求验签后客户端大面积 401：先将 `RILAPAY_API_SIGNATURE_ENABLED=false` 并重启，待调用方签名改造完成后再打开（此时 `production-hardening=true` 会因此拒绝启动，二选一处理）。
