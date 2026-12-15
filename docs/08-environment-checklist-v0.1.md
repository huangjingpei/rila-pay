# Rilapay 环境准备清单（v0.1）

| 项 | 内容 |
| --- | --- |
| 文档编号 | 08 |
| 状态 | Draft。**商户资质、密钥、域名、回调地址全部未到位**，当前只能用 mock 渠道联调（见 §1、§7） |
| 编写日期 | 2026-12-12 |
| 适用范围 | `backend`（统一支付服务端）、`docs/09-real-test-playbook-v0.1.md`（真实测试步骤手册） |
| 上游依据 | `01-payment-requirements-v0.1.md` §2.10 密钥与安全、§3 商户资质与申请资料、§4 测试与验证；`02-unified-payment-api-v0.1.md` §1 通用约定、§2 接口 |
| 对应实现 | `backend/src/main/resources/application.yml`（全部配置项）、`backend/src/main/java/com/graddu/rilapay/config/ChannelRegistry.java`（缺失判定与回落）、`backend/src/main/java/com/graddu/rilapay/config/LocalServerAddress.java`（启动告警与对外地址） |
| 编号说明 | `03` 已被 `03-open-source-payment-benchmark-review-v0.1.md` 占用、`04` 已被 `04-android-app-integration-test-plan-v0.1.md` 占用（此前 `application.yml` 与静态页指向的 `03-environment-checklist`/`04-real-test-playbook` 因此是断链）。本清单与测试手册顺延为 **08/09**，并已同步修正 `application.yml`、`static/index.html`、`static/h5.html`、`static/demo.html` 中的引用。 |

---

## 0. 阅读前提

1. **示例值不是凭证**：本文所有"示例值"只演示格式（如 `1900000001`、`wxPLACEHOLDER0000001`、`PUB_KEY_ID_0000000000000000000000000000000000`）。真实值必须由你方从平台后台获取，本文不代填、不猜测。
2. **零配置可启动**：当前代码在没有任何商户参数时也能正常启动，自动落到 mock 渠道，并保证"不静默假成功"（§2.3）。
3. **只改配置不动代码**：密钥到位后仅通过环境变量切换真实渠道，`backend` 代码零改动（§6.4）。
4. 平台后台的菜单名称与错误码随改版变化，申请前请以平台最新页面为准；本文标注的入口路径用于定位，不作为唯一依据。

---

## 1. 当前状态摘要（2026-12-12）

### 1.1 已具备

| 类别 | 项 | 证据 |
| --- | --- | --- |
| 代码 | 统一支付服务端 P1~P14 + 事件投递 + 查单补偿 + 对账 | `backend/src/main/java/com/graddu/rilapay/` |
| 渠道 | 微信支付 APIv3 官方 SDK、支付宝开放平台官方 SDK，差异收敛在适配层 | `channel/wechat/WechatPayAdapter.java`、`channel/alipay/AlipayAdapter.java` |
| 联调 | mock 双渠道全链路（下单 → 回调 → 事件 → 退款 → 对账）可跑通 | `channel/mock/`、`demo/` |
| 自动化测试 | `mvn -B test` 18 个集成用例 + 7 个安全单测通过（幂等、验签、状态机、乱序、金额/币种篡改、部分退款、对账差异与告警、关单前查单、防重放、幂等键、越权、限流、每日对账） | `src/test/java/com/graddu/rilapay/PaymentFlowIntegrationTest.java`、`SecurityGuardTest.java` |
| 页面 | 首页、H5、PC 扫码、模拟收银台、看板 | `static/index.html`、`h5.html`、`pc.html`、`mock-cashier.html`、`demo.html` |
| 构建 | `mvn -B -DskipTests package` 产出 `backend/target/rilapay-backend-0.1.0.jar` | §9 版本依据 |

### 1.2 未具备（= 当前阻塞点）

| 类别 | 缺失项 | 阻塞的验证 | 详见 |
| --- | --- | --- | --- |
| 微信 | 商户号、APIv3 密钥、商户证书私钥、平台证书/公钥、各场景 AppID、回调地址 | 微信全部真实用例（H5/JSAPI/APP/Native、退款、对账） | §7 B1~B3 |
| 支付宝 | 应用 APPID、应用私钥、支付宝公钥、产品签约、回调地址 | 支付宝全部真实用例（沙箱可先行，见 09 §5） | §7 B4~B5 |
| 域名 | 已备案域名 + 有效 HTTPS 证书 + 公网可达回调地址 | 微信 H5、微信 Native、支付宝手机网站支付、两家回调 | §7 B3 |
| 资金 | 小额测试备用金与退款审批 | 真金小额验收（01 §4.2、§4.7） | §7 B6 |
| 组织 | 密钥保管人、退款操作权限、对账责任人 | 上线前检查清单（01 §4.6） | §8 |

> 结论：**当前唯一可执行的完整链路是 mock 渠道**（09 §3）。真实渠道相关章节在文档中保留完整步骤与预期结果，但执行前提是 §7 的阻塞项解除。

---

## 2. 运行模式与回落规则

### 2.1 三种模式

| `RILAPAY_CHANNEL_MODE` | 行为 | 适用 |
| --- | --- | --- |
| `auto`（默认） | 每个渠道独立判断：该渠道配置齐全 → 真实适配器；缺失 → 该渠道 mock | 日常开发；逐个渠道补密钥的过程 |
| `mock` | 强制两个渠道都走 mock，忽略已配置的密钥 | 无密钥联调、CI、演示 |
| `real` | 期望全部真实。配置缺失时**不阻塞启动**，打印 `ERROR` 并回落 mock | 上线前确认配置完整性 |

### 2.2 缺失判定规则（决定是否会走真实渠道）

`ChannelRegistry#missingConfig` 的判定，**只有以下项全部满足才会启用真实渠道**：

| 渠道 | 必须非空 | 二选一 | 其他 |
| --- | --- | --- | --- |
| `WECHAT` | `WECHAT_MCH_ID`、`WECHAT_API_V3_KEY`（32 位）、`WECHAT_MERCHANT_SERIAL_NUMBER`、`WECHAT_NOTIFY_URL` | 私钥文件 `WECHAT_MERCHANT_PRIVATE_KEY_PATH` 必须存在；平台侧 `WECHAT_PLATFORM_PUBLIC_KEY_PATH` + `WECHAT_PLATFORM_PUBLIC_KEY_ID`，或 `WECHAT_PLATFORM_CERTIFICATE_PATH`（三者取其一组合，文件必须存在） | 至少一个 `WECHAT_APP_ID_*` 非空 |
| `ALIPAY` | `ALIPAY_APP_ID`、`ALIPAY_NOTIFY_URL`、`ALIPAY_GATEWAY_URL`（有默认值） | 应用私钥：`ALIPAY_APP_PRIVATE_KEY` 内容或 `ALIPAY_APP_PRIVATE_KEY_PATH` 文件；支付宝公钥：`ALIPAY_PUBLIC_KEY` 内容或 `ALIPAY_PUBLIC_KEY_PATH` 文件 | — |

注意：`WECHAT_H5_DOMAIN`、`WECHAT_JSAPI_AUTH_DIR`、`WECHAT_JSAPI_OAUTH_DOMAIN`、`WECHAT_NATIVE_SITE_DOMAIN`、`ALIPAY_RETURN_URL`、`ALIPAY_WAP_RETURN_URL`、`ALIPAY_SELLER_ID` **不参与**缺失判定。它们是"资质项"，平台侧没配好会表现为渠道返回 `30001/30004/40002`，而不是本地拒绝启动。

### 2.3 「不静默假成功」的四层可见性

| 层 | 证据 | 位置 |
| --- | --- | --- |
| 启动日志 | 打印 `Rilapay 渠道运行模式` 汇总表：每渠道 `mode` / `available` / `reason`，并 `WARN` 提示"存在 MOCK 渠道：不会产生真实资金" | `LocalServerAddress#logStartupSummary` |
| 查询接口 | `GET /demo/channel-status` 返回每渠道 `mode`、`available`、`missingConfig` 列表、`message` | `DemoController#channelStatus` |
| 每个响应 | 响应头 `X-Channel-Mode: WECHAT=MOCK,ALIPAY=MOCK`；P1 响应 `data.payment.channelMode` 为 `MOCK`/`REAL` | `RilapayRequestContextFilter`、`PaymentOrder.channelMode` |
| 反向拒绝 | 真实渠道下调用 `/mock/*` 直接返回 `30004`（"当前为真实模式，模拟收银台不可用"），不会伪造成功 | `MockCashierController#requireMock` |

启动日志样例（零配置）：

```
================ Rilapay 渠道运行模式 ================
  WECHAT  mode=MOCK available=false reason=缺少商户参数：WECHAT_MCH_ID, WECHAT_API_V3_KEY(32位), ...；当前使用 MOCK 渠道，不产生真实资金
  ALIPAY  mode=MOCK available=false reason=缺少商户参数：ALIPAY_APP_ID, ALIPAY_APP_PRIVATE_KEY_PATH, ...；当前使用 MOCK 渠道，不产生真实资金
  对外地址: http://127.0.0.1:8080
=====================================================
WARN  存在 MOCK 渠道：不会产生真实资金。补齐商户参数后重启即可切换到真实渠道，代码无需改动。
```

---

## 3. 环境变量逐项说明

约定：`必填` 一列指"启用该渠道真实模式所必需"；"当前状态"以 2026-12-12 仓库配置为准。

### 3.1 服务、安全与事件（13 项）

| 变量 | 默认值 | 必填 | 说明 | 示例值 | 当前状态 |
| --- | --- | --- | --- | --- | --- |
| `SERVER_PORT` | `8080` | 否 | 监听端口；随机端口仅用于测试 | `8080` | 未设置（用默认） |
| `SERVER_ADDRESS` | 空（监听全部网卡） | 生产建议 | 监听地址。生产设为 `127.0.0.1`，只允许本机 Nginx 反代，禁止外部直连 8080 | `127.0.0.1` | 已设为 `127.0.0.1` |
| `RILAPAY_CHANNEL_MODE` | `auto` | 否 | `auto`/`mock`/`real`，见 §2.1 | `mock` | 未设置（auto） |
| `RILAPAY_PUBLIC_BASE_URL` | 空 | 真机测试必填 | 给手机/扫码设备访问的地址；也用于 mock 收银台链接。为空时回落到 `http://127.0.0.1:{port}` | `http://192.168.1.10:8080` | 未设置 |
| `RILAPAY_API_SIGNATURE_ENABLED` | `false` | 上线必开 | 是否校验调用方 `X-Signature`（RSA-SHA256）。关闭时仍校验 `X-Timestamp`（±300s）与 `X-Nonce` 防重放 | `true` | 未设置（关闭） |
| `RILAPAY_CLIENT_PUBLIC_KEY` | 空 | 开启验签时必填 | 调用方公钥内容（PEM）。与下面二选一 | `-----BEGIN PUBLIC KEY-----...` | 未设置 |
| `RILAPAY_CLIENT_PUBLIC_KEY_PATH` | 空 | 同上 | 调用方公钥文件路径 | `E:\rilapay\backend\keys\client-public.pem` | 未设置 |
| `RILAPAY_EVENT_SECRET` | `dev-event-secret-change-me` | 上线必改 | 事件推送 HMAC-SHA256 密钥；内置接收端 `/demo/event-sink` 用同一密钥验签 | `whsec_9f3a7c21...`（≥32 字节随机） | 使用默认值（**上线前必须替换**） |
| `RILAPAY_EVENT_KEY_ID` | `k1` | 否 | 密钥版本，随 `X-Event-Key-Id` 下发，用于轮换 | `k2` | 未设置（k1） |
| `RILAPAY_PRODUCTION_HARDENING` | `false` | 真实收款建议开 | 生产加固 fail-fast。`false` 只告警；`true` 且 `RILAPAY_CHANNEL_MODE=real` 时，若事件密钥仍为默认值 / 回调白名单为空 / 请求验签关闭 / 任一渠道实际不是 `REAL`（SANDBOX 或 MOCK），启动自检抛异常拒绝启动；`auto`/`mock` 模式只打 WARN 不生效 | `true` | 未设置（false，仅告警） |
| `RILAPAY_EVENT_PUSH_URL` | 空 | 生产必填 | 业务方事件接收地址。为空时投递到内置 `/demo/event-sink` | `https://biz.example.com/pay/events` | 未设置（走内置接收端） |
| `RILAPAY_COMPENSATION_ENABLED` | `true` | 否 | 查单补偿 + 超时关单任务开关 | `true` | 未设置（开启） |
| `RILAPAY_COMPENSATION_INTERVAL_MS` | `15000` | 否 | 补偿扫描间隔（毫秒）；`paying-timeout-seconds` 默认 120s（写在 yml，未暴露环境变量） | `30000` | 未设置 |
| `RILAPAY_NOTIFY_IP_WHITELIST` | 空 | 上线必填 | 回调来源 IP 白名单，逗号分隔，支持精确 IP 与 CIDR。**留空不拦截，但启动与首次回调都会写告警 `NOTIFY_IP_WHITELIST_MISSING`**（不是静默放行） | `203.0.113.10,198.51.100.0/24` | 未设置（已告警） |
| `RILAPAY_LIMIT_ENABLED`<br>`RILAPAY_LIMIT_IP_QPS`<br>`RILAPAY_LIMIT_USER_QPS` | `true`<br>`30`<br>`5` | 否 | 限流开关与阈值（单 IP / 单调用方 QPS，对应 02 §2.0）；超限返回 HTTP 429 + `40003` + `Retry-After` | `true`/`30`/`5` | 默认值 |
| `RILAPAY_LARGE_AMOUNT_THRESHOLD` | `1000000` | 否 | 单笔下大额告警阈值（分），**只告警不拦截**；同一 IP 短时多笔由 `rilapay.limit.burst-*` 控制 | `500000` | 默认值 |
| `RILAPAY_RECON_DAILY_CRON` | `0 30 2 * * *` | 否 | 每日账务平衡校验的执行时间（Asia/Shanghai），为每个渠道对 T-1 账单发起对账 | `0 0 3 * * *` | 默认值 |
| `MOCK_NOTIFY_DELAY_MS` | `300` | 否 | mock 渠道回调投递延迟，用于观察异步链路 | `0`（测试用） | 未设置 |
| `MOCK_LATENCY_MS` | `20` | 否 | mock 渠道接口模拟耗时 | `0`（测试用） | 未设置 |

### 3.2 微信支付 APIv3（17 项）

来源统一为：**微信支付商户平台**（`pay.weixin.qq.com`）→ 账户中心 / 产品中心，以及 **微信开放平台**（`open.weixin.qq.com`，App 支付）与 **微信公众平台**（`mp.weixin.qq.com`，JSAPI/小程序）。

| 变量 | 必填 | 来源与格式 | 示例值（占位） | 缺失时的现象 | 当前状态 |
| --- | --- | --- | --- | --- | --- |
| `WECHAT_MCH_ID` | 是 | 商户平台 → 账户中心 → 商户信息，10 位数字 | `1900000001` | 无法启用真实渠道；下单被拒 | **未配置** |
| `WECHAT_API_V3_KEY` | 是 | 账户中心 → API 安全 → 设置 APIv3 密钥，**32 位**字母数字 | `0123456789abcdef0123456789abcdef` | 回调密文无法解密（`30002`） | **未配置** |
| `WECHAT_MERCHANT_SERIAL_NUMBER` | 是 | 账户中心 → API 安全 → API 证书，证书序列号（十六进制大写） | `5157F09EFDC096DE15EBE81A47057A72_...` | 请求签名失败 `30002` | **未配置** |
| `WECHAT_MERCHANT_PRIVATE_KEY_PATH` | 是 | 申请 API 证书时下载的 `apiclient_key.pem` 绝对路径 | `E:\rilapay\backend\keys\apiclient_key.pem` | 文件不存在会列入 `missingConfig`（判定含"文件是否存在"） | **未配置** |
| `WECHAT_PLATFORM_PUBLIC_KEY_PATH` | 二选一（推荐） | 账户中心 → API 安全 → 平台公钥，下载的 `pub_key.pem` | `...\keys\wechatpay_pub_key.pem` | 缺该项且无证书 → 无法验签解密 | **未配置** |
| `WECHAT_PLATFORM_PUBLIC_KEY_ID` | 与上行成对 | 形如 `PUB_KEY_ID_` + 长串 | `PUB_KEY_ID_0000000000000000000000000000000000` | 公钥模式失效，回落证书模式判定 | **未配置** |
| `WECHAT_PLATFORM_CERTIFICATE_PATH` | 二选一（旧模式） | 平台证书文件 `wechatpay_*.pem` | `...\keys\wechatpay_1234567.pem` | 平台证书有有效期，过期会验签失败 | **未配置** |
| `WECHAT_NOTIFY_URL` | 是 | 你方公网 HTTPS 地址，指向 `POST /v1/notify/wechat` | `https://pay.example.com/v1/notify/wechat` | 真实渠道下单会被平台拒绝（无回调地址） | **未配置** |
| `WECHAT_APP_ID_APP` | APP 场景必填 | 开放平台 → 移动应用 AppID，需与包名+签名 MD5 一致 | `wxPLACEHOLDER0000001` | `appid` 与商户号不匹配 → `30001/30004` | **未配置** |
| `WECHAT_APP_ID_H5` | H5 场景必填 | 开放平台 → 网站应用 / 公众号 AppID（与 H5 支付域名对应） | `wxPLACEHOLDER0000002` | H5 下单失败（`APPID_MCHID_NOT_MATCH`） | **未配置** |
| `WECHAT_APP_ID_JSAPI` | JSAPI 必填 | 公众平台 → 服务号 AppID | `wxPLACEHOLDER0000003` | JSAPI 下单/`openId` 校验失败 | **未配置** |
| `WECHAT_APP_ID_MINI_PROGRAM` | 小程序必填 | 公众平台 → 小程序 AppID | `wxPLACEHOLDER0000004` | 小程序支付不可用 | **未配置** |
| `WECHAT_APP_ID_NATIVE` | Native 必填 | 与 Native 网站域名对应的 AppID | `wxPLACEHOLDER0000005` | Native 下单失败 | **未配置** |
| `WECHAT_H5_DOMAIN` | H5 必配（平台侧） | 商户平台 → 产品中心 → H5 支付 → 支付域名（已备案） | `pay.example.com` | 仅本地自检提示；平台侧未配则下单报域名不合法 | **未配置** |
| `WECHAT_JSAPI_AUTH_DIR` | JSAPI 必配（平台侧） | 商户平台 → JSAPI 支付授权目录（精确到子目录，以 `/` 结尾） | `https://pay.example.com/h5/` | `wx.config` / 支付授权失败 | **未配置** |
| `WECHAT_JSAPI_OAUTH_DOMAIN` | JSAPI 必配（平台侧） | 公众平台 → 网页授权域名 | `pay.example.com` | 无法获取 `openId` | **未配置** |
| `WECHAT_NATIVE_SITE_DOMAIN` | Native 必配（平台侧） | 商户平台 → Native 支付 → 支付授权目录/网站域名 | `pay.example.com` | `codeUrl` 可生成但扫码提示域名不符 | **未配置** |

### 3.3 支付宝开放平台（11 项）

来源统一为：**支付宝开放平台**（`open.alipay.com`）→ 控制台 → 应用 → 开发设置 / 产品中心。沙箱在"开发工具 → 沙箱"。

| 变量 | 必填 | 来源与格式 | 示例值（占位） | 缺失时的现象 | 当前状态 |
| --- | --- | --- | --- | --- | --- |
| `ALIPAY_APP_ID` | 是 | 控制台 → 应用详情，16 位数字 | `2021000000000000` | 无法启用真实渠道 | **未配置** |
| `ALIPAY_APP_PRIVATE_KEY` | 二选一 | 应用私钥（PKCS8，单行字符串），与 `*_PATH` 二选一 | `MIIEvQIBADANBg...` | 签名失败 `30002` | **未配置** |
| `ALIPAY_APP_PRIVATE_KEY_PATH` | 二选一 | 应用私钥文件绝对路径（推荐，避免命令行转义） | `E:\rilapay\backend\keys\alipay-app-private.pem` | 判定含"文件是否存在" | **未配置** |
| `ALIPAY_PUBLIC_KEY` | 二选一 | **支付宝公钥**（不是应用公钥！） | `MIIBIjANBgkqhkiG...` | 回调验签必然失败 | **未配置** |
| `ALIPAY_PUBLIC_KEY_PATH` | 二选一 | 支付宝公钥文件路径 | `...\keys\alipay-public.pem` | 同上 | **未配置** |
| `ALIPAY_GATEWAY_URL` | 是（有默认） | 生产 `https://openapi.alipay.com/gateway.do`；沙箱 `https://openapi-sandbox.dl.alipaydev.com/gateway.do` | 生产默认值 | 网关写错则全部请求 404/验签失败 | 用默认（生产网关） |
| `ALIPAY_SANDBOX` | 否 | 标记位，`true` 时按沙箱语义处理 | `false` | 不影响签名，属显式提示 | 未设置（false） |
| `ALIPAY_NOTIFY_URL` | 是 | 你方公网 HTTPS 地址，指向 `POST /v1/notify/alipay` | `https://pay.example.com/v1/notify/alipay` | 收不到异步通知，只能靠查单补偿 | **未配置** |
| `ALIPAY_RETURN_URL` | 建议 | 同步跳转地址（仅前端展示，不作支付依据） | `https://pay.example.com/h5.html?paid=1` | 用户看不到回跳页，不影响入账 | **未配置** |
| `ALIPAY_SELLER_ID` | 建议 | 商家中心 → 账号（2088 开头） | `2088000000000000` | 无法校验通知来源的 seller_id | **未配置** |
| `ALIPAY_WAP_RETURN_URL` | 建议 | 手机网站支付回跳地址 | `https://pay.example.com/h5.html?paid=1` | 无回跳 | **未配置** |

> `ALIPAY_SANDBOX=true` 时仍需把 `ALIPAY_GATEWAY_URL` 指到沙箱网关。两个开关分开配置是刻意的：避免"以为在沙箱、实际打生产"。

---

## 4. 资质与账号清单（与变量映射）

沿用 01 §3.3/§3.4 编号，只保留与本服务端配置直接相关的项。

| 编号 | 资质 / 账号 | 产出物 | 对应变量 | 入口 | 阻塞级别 |
| --- | --- | --- | --- | --- | --- |
| W1 | 微信支付商户号（普通商户） | 商户号 | `WECHAT_MCH_ID` | pay.weixin.qq.com | P0（阻塞微信全部） |
| W2 | 微信小程序 + 微信认证 | 小程序 AppID | `WECHAT_APP_ID_MINI_PROGRAM` | mp.weixin.qq.com | P2（仅小程序场景） |
| W3 | 小程序备案 | 备案号 | —（平台上架要求） | mp.weixin.qq.com | P2 |
| W4 | 微信公众号（服务号）+ 认证 | 服务号 AppID | `WECHAT_APP_ID_JSAPI` | mp.weixin.qq.com | P2（仅 JSAPI） |
| W5 | 开放平台账号 + 移动应用 | 移动应用 AppID | `WECHAT_APP_ID_APP` | open.weixin.qq.com | P2（仅 APP） |
| W6 | 商户号与 AppID 绑定 | 绑定关系 | 无（后台动作） | 商户平台 → 经营场景管理 | P0（不绑定则 `APPID_MCHID_NOT_MATCH`） |
| W7 | 产品权限：H5 / Native / JSAPI / APP | 产品开通 | 无（后台动作） | 商户平台 → 产品中心 | P0（H5/Native 需额外材料） |
| W8 | API 证书 + APIv3 密钥 | 私钥 PEM、证书序列号、32 位密钥 | `WECHAT_MERCHANT_PRIVATE_KEY_PATH`、`WECHAT_MERCHANT_SERIAL_NUMBER`、`WECHAT_API_V3_KEY` | 商户平台 → API 安全 | P0 |
| W8b | 平台证书 / 平台公钥 | `wechatpay_*.pem` 或 `pub_key.pem` + 公钥 ID | `WECHAT_PLATFORM_CERTIFICATE_PATH` 或 `WECHAT_PLATFORM_PUBLIC_KEY_PATH`+`ID` | 商户平台 → API 安全 | P0 |
| W9 | 结算账户与费率 | 结算周期/费率 | — | 商户平台 → 结算 | P3（影响验收对账口径） |
| A1 | 企业支付宝 + 企业实名 | 企业账号 | — | alipay.com | P0 |
| A2 | 开放平台开发者入驻 | 开发者身份 | — | open.alipay.com | P0 |
| A3 | 创建应用（移动/网页/小程序） | APPID | `ALIPAY_APP_ID` | 控制台 → 创建应用 | P0 |
| A4 | 接口加签方式（RSA2 公钥模式） | 应用私钥 + **支付宝公钥** | `ALIPAY_APP_PRIVATE_KEY(_PATH)`、`ALIPAY_PUBLIC_KEY(_PATH)` | 应用 → 开发设置 → 接口加签方式 | P0 |
| A5 | 产品签约：APP 支付 / 手机网站支付 / 电脑网站支付 / 当面付 / 小程序支付 | 产品生效 | —（影响 `capability` 真实性） | 产品中心 → 签约 | P1（H5=NATIVE 场景依赖） |
| A6 | 支付宝小程序 + 企业认证 | 小程序 APPID | —（一期未实现小程序端） | 开放平台 | P3 |
| A7 | 商家账号与对公结算卡 | 结算账户 | `ALIPAY_SELLER_ID` | 商家中心 | P2 |
| A8 | 对账单下载权限 | 账单接口可用 | —（`P10/P13` 依赖） | 商家中心 / 开放平台 | P1（否则对账报 `60001/60002`） |

域名与备案（01 §3.5）：`ICP 备案 + HTTPS + 域名三处一致性` 是不可控的关键路径，建议立即启动，不要等开发完成。

---

## 5. 密钥与证书的存放约定

| 约定 | 要求 |
| --- | --- |
| 存放位置 | 统一放 `backend/keys/`（本仓库当前未纳入版本控制；一旦纳入 git，必须把 `backend/keys/` 与 `*.pem` 加入忽略） |
| 注入方式 | 只通过环境变量（路径型变量传绝对路径），**不允许**把私钥内容写进 `application.yml` 后提交 |
| 文件权限 | 仅运行账户可读；Windows 下建议放在非共享目录并限制 ACL |
| 备份 | 私钥丢失需重新申请证书，务必离线备份；`WECHAT_API_V3_KEY` 泄露必须立即轮换，否则历史回调可被解密 |
| 轮换 | 支付宝支持新旧公钥过渡；微信平台公钥/证书按有效期提前更新；事件密钥通过 `RILAPAY_EVENT_KEY_ID` 双密钥并行 7 天后停旧 |
| 环境隔离 | 沙箱/测试/生产三套密钥不得混用；`ALIPAY_GATEWAY_URL` 与 `ALIPAY_SANDBOX` 必须成对正确 |

Windows 建议目录（占位，非真实文件）：

```
backend/keys/
├─ apiclient_key.pem              # 微信商户 API 证书私钥
├─ wechatpay_pub_key.pem          # 微信平台公钥（推荐）
├─ alipay-app-private.pem         # 支付宝应用私钥
├─ alipay-public.pem              # 支付宝公钥
└─ client-public.pem              # 调用方（业务系统）公钥，用于 X-Signature 验签
```

---

## 6. 配置自检与切换

### 6.1 设置环境变量（PowerShell）

```powershell
# 方式一：仅当前窗口有效（推荐用于验证）
$env:SERVER_PORT = "8080"
$env:RILAPAY_CHANNEL_MODE = "auto"
$env:RILAPAY_PUBLIC_BASE_URL = "http://192.168.1.10:8080"

# 方式二：写入用户级环境变量（需要新开窗口生效）
[Environment]::SetEnvironmentVariable("RILAPAY_CHANNEL_MODE", "auto", "User")

# 方式三：写一个不上库的启动脚本 start-local.ps1，把全部变量集中在一处
```

### 6.2 启动并核对启动告警

```powershell
cd e:\rilapay\backend
mvn -B -DskipTests package
java -jar target\rilapay-backend-0.1.0.jar
```

预期：

1. 日志出现 `================ Rilapay 渠道运行模式 ================`，两个渠道均 `mode=MOCK`、`reason` 里列出缺失变量名。
2. `Started RilapayApplication` 之后无异常退出（**缺密钥不影响启动**）。
3. 若 `RILAPAY_CHANNEL_MODE=real` 且配置不全，会额外出现 `ERROR ... 已回落 MOCK 渠道，不会产生真实资金`。

### 6.3 自检接口

```powershell
# 渠道模式与缺失项（无需签名）
curl.exe -s http://127.0.0.1:8080/demo/channel-status

# 能力查询（需要 X-Timestamp / X-Nonce；本仓库页面会自动带）
curl.exe -s "http://127.0.0.1:8080/v1/capabilities?scene=H5" `
  -H "X-Timestamp: $([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())" `
  -H "X-Nonce: check-$([guid]::NewGuid().ToString('N').Substring(0,12))"
```

判定标准：

| 检查 | 期望 |
| --- | --- |
| `/demo/channel-status` 的 `missingConfig` | 与你实际未提供的变量一致（**这是你的待办清单**） |
| 响应头 `X-Channel-Mode` | `WECHAT=MOCK,ALIPAY=MOCK` 或 `...=REAL`，与日志一致 |
| `mvn -B test` | `Tests run: 7, Failures: 0, Errors: 0` |

### 6.4 切换到真实渠道（代码零改动）

1. 按 §3 配齐目标渠道变量（微信优先补 `MCH_ID`/`API_V3_KEY`/证书私钥/平台公钥/`NOTIFY_URL`/对应 AppID）。
2. 保证 `RILAPAY_PUBLIC_BASE_URL` 或 `WECHAT_NOTIFY_URL`/`ALIPAY_NOTIFY_URL` 指向**公网 HTTPS** 可达地址。
3. 重启服务 → 看启动日志该渠道变 `mode=REAL, available=true` → `GET /demo/channel-status` 的 `missingConfig` 为空。
4. 执行 09 文档第 4/5 章的小额真金用例；`/mock/*` 随即失效（返回 `30004`，这是预期）。

---

## 7. 阻塞点清单（需要你提供什么）

| 编号 | 需要你提供 | 对应变量 | 解锁什么 | 当前替代方案 |
| --- | --- | --- | --- | --- |
| B1 | 微信商户号 + APIv3 密钥 + 商户证书私钥 + 平台公钥（或平台证书） | `WECHAT_MCH_ID`、`WECHAT_API_V3_KEY`、`WECHAT_MERCHANT_SERIAL_NUMBER`、`WECHAT_MERCHANT_PRIVATE_KEY_PATH`、`WECHAT_PLATFORM_PUBLIC_KEY_PATH`+`ID` | 微信真实下单/退款/回调 | mock 全链路（09 §3） |
| B2 | 各场景 AppID 及"商户号 ↔ AppID"绑定完成截图 | `WECHAT_APP_ID_*` | 微信 H5/JSAPI/APP/Native 对应场景 | mock 对应场景 |
| B3 | 已备案域名 + 有效 HTTPS 证书 + 公网可达回调地址 | `WECHAT_NOTIFY_URL`、`ALIPAY_NOTIFY_URL`、`RILAPAY_PUBLIC_BASE_URL` | 两家真实异步通知、H5 跳转、PC 扫码真机 | mock 自回调（本机端口） |
| B4 | 支付宝应用 APPID + 应用私钥 + 支付宝公钥 | `ALIPAY_APP_ID`、`ALIPAY_APP_PRIVATE_KEY(_PATH)`、`ALIPAY_PUBLIC_KEY(_PATH)` | 支付宝真实下单/退款/回调 | 沙箱前置（09 §5.1）或 mock |
| B5 | 支付宝产品签约状态（手机网站/电脑网站/当面付/APP） | 无（后台） | 支付宝对应场景与对账权限 | 沙箱可用部分能力 |
| B6 | 小额测试备用金与退款审批流程 | 无 | 真金小额验收（01 §4.2、§4.7） | 无法替代 |
| B7 | 密钥保管人、退款操作人、对账责任人 | 无 | 上线前检查项（01 §4.6） | 文档约定（§8） |
| B8 | 业务方事件接收地址与密钥 | `RILAPAY_EVENT_PUSH_URL`、`RILAPAY_EVENT_SECRET` | 事件投递到真实业务系统 | 内置 `/demo/event-sink`（有验签/去重/乱序统计） |

> 以上任一项未提供时，对应真实用例必须标记为"阻塞"，**不允许用 mock 结果冒充真实渠道结果**，也不允许在文档/汇报中写成"已验证"。

---

## 8. 角色与权限（上线前必须落定）

| 角色 | 职责 | 需要的权限 | 约束 |
| --- | --- | --- | --- |
| 密钥保管人 | 生成/下载/轮换 API 证书、APIv3 密钥、平台公钥，注入环境变量 | 商户平台超管、支付宝应用管理员 | 不承担日常退款操作（职责分离） |
| 支付运维 | 查单、关单、事件重放、渠道开关 | 服务端运维 + 只读商户后台 | 不可导出密钥 |
| 退款操作人 | 发起/复核退款 | 服务端退款接口权限（建议加审批） | 超过阈值需第二人复核（01 §3.6） |
| 对账责任人 | 每日对账、差异处置、账单归档 | 账单下载权限 + 对账接口 | 差异闭环留痕（P12 `handleRemark`） |
| 开发 | 联调与排障 | 测试环境账号 | 生产密钥不可见（用代签服务） |

审计要求：退款、关单、对账重跑、密钥变更四类操作必须有操作人、时间、原因记录（01 §4.6）。

---

## 9. 版本依据（技术栈与工具链）

| 组件 | 版本 | 依据 | 说明 |
| --- | --- | --- | --- |
| Spring Boot | **4.2.0** | Maven Central 上 `spring-boot-starter-parent` 当前最新 release（2026-11-19 更新）；parent POM 声明 `java.version=17` | 选定后按该 BOM 管理其余依赖，不手写版本号 |
| JDK | 17（本机 17.0.15 / 17.0.16 实测） | `backend/pom.xml` 的 `java.version=17` | Spring Boot 4.x 的基线是 Java 17+；不要降到 11 |
| Spring Framework | 7.1.0 | 由 Boot 4.2.0 BOM 传递 | 与 3.x 有包名/API 差异（已踩坑见下） |
| Hibernate / Tomcat / Jackson | 7.4.15 / 11.0.27 / Jackson 3（`tools.jackson`） | BOM 传递，构建产物核对 | Jackson 3 不再支持 `spring.jackson.serialization.write-dates-as-timestamps` |
| H2 | 2.5.252 | BOM 传递 | 文件库 URL 用 `MODE=MySQL;AUTO_RECONNECT=TRUE`（不再支持 `AUTO_SERVER=TRUE` 组合） |
| 微信支付 SDK | `com.github.wechatpay-apiv3:wechatpay-java:0.2.17` | 官方 SDK，仓库显式声明 | 只用官方 SDK，不手写签名/解密 |
| 支付宝 SDK | `com.alipay.sdk:alipay-sdk-java:4.40.1107.ALL` | 官方 SDK，仓库显式声明 | 同上 |
| 二维码 | `com.google.zxing:core` + `javase:3.5.4` | 服务端生成 PNG | 不依赖前端 CDN |

已在 Spring Boot 4 上验证过的迁移点（供后续升级参考）：

| 变化 | 处理 |
| --- | --- |
| `WebServerInitializedEvent` 包名改为 `org.springframework.boot.web.server.context` | `LocalServerAddress` 已按新包导入 |
| `TestRestTemplate` 移出 starter-test | 集成测试改用 `java.net.http.HttpClient` |
| 自动配置已有 bean 名 `requestContextFilter` | 自定义过滤器改名 `RilapayRequestContextFilter`，避免 bean 冲突 |

---

## 10. 一页版配置模板（复制后逐项替换）

```powershell
# ============ 通用 ============
$env:SERVER_PORT = "8080"
$env:RILAPAY_CHANNEL_MODE = "auto"
$env:RILAPAY_PUBLIC_BASE_URL = "https://pay.example.com"   # 真机/扫码必需；本地联调可留空
$env:RILAPAY_API_SIGNATURE_ENABLED = "false"              # 上线前改 true 并配置 client 公钥
$env:RILAPAY_EVENT_SECRET = "请替换为32字节以上随机串"
$env:RILAPAY_EVENT_KEY_ID = "k1"
$env:RILAPAY_EVENT_PUSH_URL = ""                          # 留空 = 内置 /demo/event-sink

# ============ 微信支付 APIv3 ============
$env:WECHAT_MCH_ID = ""
$env:WECHAT_API_V3_KEY = ""                               # 32 位
$env:WECHAT_MERCHANT_SERIAL_NUMBER = ""
$env:WECHAT_MERCHANT_PRIVATE_KEY_PATH = "E:\rilapay\backend\keys\apiclient_key.pem"
$env:WECHAT_PLATFORM_PUBLIC_KEY_PATH = "E:\rilapay\backend\keys\wechatpay_pub_key.pem"
$env:WECHAT_PLATFORM_PUBLIC_KEY_ID = ""                   # PUB_KEY_ID_...
$env:WECHAT_PLATFORM_CERTIFICATE_PATH = ""                # 旧证书模式二选一
$env:WECHAT_NOTIFY_URL = "https://pay.example.com/v1/notify/wechat"
$env:WECHAT_H5_DOMAIN = "pay.example.com"
$env:WECHAT_JSAPI_AUTH_DIR = "https://pay.example.com/h5/"
$env:WECHAT_JSAPI_OAUTH_DOMAIN = "pay.example.com"
$env:WECHAT_NATIVE_SITE_DOMAIN = "pay.example.com"
$env:WECHAT_APP_ID_APP = ""
$env:WECHAT_APP_ID_H5 = ""
$env:WECHAT_APP_ID_JSAPI = ""
$env:WECHAT_APP_ID_MINI_PROGRAM = ""
$env:WECHAT_APP_ID_NATIVE = ""

# ============ 支付宝开放平台 ============
$env:ALIPAY_APP_ID = ""
$env:ALIPAY_APP_PRIVATE_KEY_PATH = "E:\rilapay\backend\keys\alipay-app-private.pem"
$env:ALIPAY_PUBLIC_KEY_PATH = "E:\rilapay\backend\keys\alipay-public.pem"
$env:ALIPAY_GATEWAY_URL = "https://openapi.alipay.com/gateway.do"
$env:ALIPAY_SANDBOX = "false"
$env:ALIPAY_NOTIFY_URL = "https://pay.example.com/v1/notify/alipay"
$env:ALIPAY_RETURN_URL = "https://pay.example.com/h5.html?paid=1"
$env:ALIPAY_WAP_RETURN_URL = "https://pay.example.com/h5.html?paid=1"
$env:ALIPAY_SELLER_ID = ""

# ============ 启动 ============
cd e:\rilapay\backend
java -jar target\rilapay-backend-0.1.0.jar
```

---

## 11. 相关文档

| 文档 | 用途 |
| --- | --- |
| `01-payment-requirements-v0.1.md` | 业务需求、资质清单原文（§3）、测试分层（§4） |
| `02-unified-payment-api-v0.1.md` | 字段级接口契约（P1~P14、事件、错误码） |
| `09-real-test-playbook-v0.1.md` | 按端按平台的真实测试步骤、预期结果、排查点、mock 全链路 |
| `03-open-source-payment-benchmark-review-v0.1.md` | 开源实现对照与评审意见（其 P2-9 断链问题已由本文修正） |

**文档结束 · v0.1 · 阻塞项见 §7**
