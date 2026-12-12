# rilapay

统一支付服务端 + 多端接入 demo。对外只暴露一套统一接口，微信支付与支付宝的差异全部收敛在渠道适配层（`backend/src/main/java/com/graddu/rilapay/channel/`），业务代码与三个客户端都不出现渠道专属的业务路径。

- 服务端：Spring Boot 4.2.0 / Java 17 / H2（文件库，`backend/data/`），端口 8080
- 客户端：Android（Kotlin）、微信小程序、支付宝小程序
- 契约：唯一依据是 [`docs/02-unified-payment-api-v0.1.md`](docs/02-unified-payment-api-v0.1.md)

## 1. 能力范围

已实现（均有代码与测试）：下单预支付、查单、同步查单、关单（含关单前向渠道确认）、退款、退款查单与重试、平台回调（验签/去重/重投/死信）、渠道账单下载与逐笔对账（含退款逐笔）、事件推送（outbox + 重试）、查单/退款补偿任务、每日账务平衡校验、告警落库、限流与 nonce 防重放、渠道熔断、订单归属校验。

**未实现**的部分列在第 7 节，不要当成已有能力。

## 2. 目录结构

```
rilapay/
├── backend/                       # 服务端（不含任何客户端代码）
│   ├── pom.xml
│   ├── src/main/java/com/graddu/rilapay/
│   │   ├── api/                   # HTTP 入口：统一接口、回调、验签/限流过滤器、运维接口
│   │   ├── channel/               # 渠道适配层：wechat / alipay / mock，SPI 与熔断装饰器
│   │   ├── domain/                # 实体、仓储、领域服务（支付/退款/回调/对账/事件/补偿）
│   │   ├── config/                # 配置属性、渠道注册、启动安全自检、熔断器
│   │   ├── common/                # 统一响应、错误码、加解密、指标、限流器
│   │   └── demo/                  # 联调看板与 mock 收银台的后端支撑接口
│   ├── src/main/resources/static/ # 首页 / H5 / PC 扫码 / 联调看板 / mock 收银台
│   └── mock-gateway/              # Node 零依赖 Stub 网关（8787），只实现统一接口契约
├── apps/
│   ├── android/                   # Android demo（Gradle wrapper 已入库）
│   ├── wechat-miniprogram/        # 微信小程序 demo（wx.requestPayment）
│   ├── alipay-miniprogram/        # 支付宝小程序 demo（my.tradePay）
│   └── check-unified-api.mjs      # 约束自检：客户端不得出现渠道专属业务路径
└── docs/                          # 01~09，见第 5 节
```

## 3. 快速开始：无商户密钥跑通「下单 → 支付 → 退款」

不需要任何微信/支付宝密钥。服务端在 `rilapay.channel-mode=auto`（默认）时检测不到商户参数会**回落 MOCK 渠道**，并在启动日志与 `/v1/capabilities` 里明确标注 `mode=MOCK`、缺失了哪些配置——不会假装成真实渠道。

```powershell
cd backend
mvn -B spring-boot:run        # 需要 JDK 17；启动后 http://127.0.0.1:8080
```

然后按顺序验证（全部在浏览器完成）：

1. 打开 `http://127.0.0.1:8080/h5.html`，填金额下单。
   - 也可以打开 `http://127.0.0.1:8080/pc.html` 验证扫码场景（二维码由服务端生成）。
2. 下单响应里的 `nextAction` 会引导到 mock 收银台
   `http://127.0.0.1:8080/mock-cashier.html?outTradeNo=<订单号>&channel=WECHAT`。
3. 在收银台点「支付成功」：服务端收到 mock 回调（走真实验签逻辑），订单变为 `PAID`，页面轮询到结果。
4. 在页面或联调看板对已支付订单发起退款：退款单先落库再调渠道，最终为 `SUCCESS`，订单 `refundedAmount` 累加。
5. 打开 `http://127.0.0.1:8080/demo.html` 查看联调看板：订单、退款、回调记录、事件、mock 渠道账本。

命令行复核（服务端仍在运行时）：

```powershell
# 下单
curl.exe -s -X POST http://127.0.0.1:8080/v1/payments `
  -H "Content-Type: application/json" -H "X-Timestamp: $(Get-Date -UFormat %s)" -H "X-Nonce: n1" `
  -d '{"outTradeNo":"R20261212001","channel":"WECHAT","scene":"H5","amount":1,"currency":"CNY","subject":"测试","clientIp":"203.0.113.10"}'

# 查单
curl.exe -s "http://127.0.0.1:8080/v1/payments/R20261212001?refresh=true" -H "X-Timestamp: $(Get-Date -UFormat %s)" -H "X-Nonce: n2"
```

> 对账联调：mock 渠道会为已支付订单生成当日账单，`POST /v1/recons` 传入 `billDate` 即可发起对账，差异会写入 `recon_diff` 并产生 `RECON_DIFF` 告警（可在 `GET /v1/ops/alerts` 查看）。

三个客户端若只想验证端内流程，可以改用 Node Stub 网关（零依赖，不用启动 Java 服务）：

```powershell
node backend/mock-gateway/server.js      # http://127.0.0.1:8787
node backend/mock-gateway/smoke-test.mjs # 契约冒烟：PASS=19 FAIL=0
start http://127.0.0.1:8787/             # 联调控制台，可模拟支付成功/关单
```

## 4. 配置指引

服务端所有商户参数集中在 `backend/src/main/resources/application.yml`，只通过环境变量注入；完整清单、默认值、上线前检查项见
[`docs/08-environment-checklist-v0.1.md`](docs/08-environment-checklist-v0.1.md)。

要点：

- **缺配置不会静默假成功**。启动时 `SecurityStartupCheck` 会写告警（`alert_record`）；渠道缺参数会回落 MOCK 并在 `/v1/capabilities` 标注 `mode=MOCK` 与 `missingConfig`；回调来源 IP 白名单未配置会写 `NOTIFY_IP_WHITELIST_MISSING` 告警，而不是当作已配置。
- 关键环境变量：`RILAPAY_CHANNEL_MODE`（auto/mock/real）、微信 `RILAPAY_WECHAT_*`、支付宝 `RILAPAY_ALIPAY_*`、`RILAPAY_NOTIFY_IP_WHITELIST`、`RILAPAY_LIMIT_*`、`RILAPAY_EVENT_SECRET`。
- 契约要求所有 `/v1/*` 请求带 `X-Timestamp` 与 `X-Nonce`（防重放，nonce 落库去重）；`X-Signature` 验签由 `RILAPAY_API_SIGNATURE_ENABLED` 控制；写接口可选 `Idempotency-Key`，同键不同请求体返回 `10001`。

## 5. 文档索引

| 文档 | 内容 |
| --- | --- |
| [01 需求](docs/01-payment-requirements-v0.1.md) | 资金规则、状态机、退款额度、回调幂等、对账口径——所有实现的上位约束 |
| [02 接口契约](docs/02-unified-payment-api-v0.1.md) | 统一包络、P1~P14 字段、错误码、回调应答格式——对外唯一契约 |
| [03 对标评审](docs/03-open-source-payment-benchmark-review-v0.1.md) | 对照开源支付系统的 P0/P1/P2 问题清单、修复状态、未做项与取舍 |
| [04 Android 联调](docs/04-android-app-integration-test-plan-v0.1.md) | Android demo 的构建、stub/生产切换与真机用例 |
| [05 微信小程序联调](docs/05-wechat-miniprogram-integration-test-plan-v0.1.md) | 微信小程序的配置、拉起支付与验收步骤 |
| [06 支付宝小程序联调](docs/06-alipay-miniprogram-integration-test-plan-v0.1.md) | 支付宝小程序的配置、`my.tradePay` 与验收步骤 |
| [07 演示手册](docs/07-demo-runbook-and-placeholders-v0.1.md) | 5 分钟跑通、占位配置总表、阻塞点汇总、已验证项 |
| [08 环境清单](docs/08-environment-checklist-v0.1.md) | 环境变量与商户参数清单、缺失后果、上线前检查表 |
| [09 真机测试剧本](docs/09-real-test-playbook-v0.1.md) | 真实渠道联调的操作顺序、观察点与失败判定 |

## 6. 测试

```powershell
# 全部测试（18 个集成用例 + 7 个安全单测，使用 H2 内存库，不需要任何外部服务）
cd backend
mvn -B test

# 只跑某一类
mvn -B test -Dtest=PaymentFlowIntegrationTest   # 支付/退款/回调/对账主链路
mvn -B test -Dtest=SecurityGuardTest            # 限流、回调来源 IP 白名单

# 客户端侧自检
node apps/check-unified-api.mjs                 # 禁止渠道专属业务路径
node apps/android/scripts/check-kotlin-comments.mjs
node backend/mock-gateway/smoke-test.mjs        # 需先启动 8787 Stub
```

集成测试通过 `java.net.http.HttpClient` 打真实端口（`@SpringBootTest(RANDOM_PORT)`），覆盖：幂等重放、回调验签失败、状态机乱序、金额与币种篡改、部分退款累计与并发、对账差异与告警、关单前查单、nonce 重放、幂等键冲突、越权访问、每日对账任务。

## 7. 已知限制与阻塞

**需要资质/密钥才能做真实支付（当前不可用，不是代码缺陷）**

- 微信支付：已认证的商户号（`mchId`）、APIv3 密钥、商户 API 私钥与证书序列号、平台证书/公钥（或自动下载证书的网络条件）、已绑定的 AppID。
- 支付宝：开放平台应用（`appId`）、应用私钥、支付宝公钥、已签约的支付产品与收款账号。
- 回调需公网可达的 HTTPS 域名（`RILAPAY_*_NOTIFY_URL`），本地只能靠 mock 渠道或内网穿透联调。
- 具体缺什么、缺了会怎样：见 `docs/08` 与 `docs/07 §6`（阻塞点 B1~B7）。

**客户端侧**

- Android：`apps/android/local.properties`（`sdk.dir`）不入库，换机需在 Android Studio 中重新生成；构建命令 `.\gradlew.bat :app:assembleDebug`（wrapper 已固定 Gradle 8.14.5）。
- Android 产物是 **debug 包**，使用 debug 签名，**不能上架**；微信开放平台的移动应用必须用「正式签名的包名 + 签名指纹」登记后才能拉起支付，换成正式签名需自行配置 `signingConfig`。
- 两个小程序里的 `appId` 均为占位（`wxPLACEHOLDER0000000`、`2021PLACEHOLDER0000`），需替换为已认证 AppID，并在平台侧配置 HTTPS 的 request 合法域名。
- 三端默认 `signMode=stub`，只用于本地 Stub 网关；接真实服务必须改成 `signService`（代签）或由后端直连渠道。

**服务端能力边界**

- 对账只做到「差异落库 + 告警 + 差异查询」，差异的 `AUTO_FIXED/MANUAL_FIXED/IGNORED` 写接口未实现。
- 限流、熔断、幂等与 nonce 计数是**单实例内存/单库**实现：多实例部署时每个实例各自限流与熔断，跨实例互斥（分布式锁）未做。
- 未接 actuator/Prometheus：指标通过 `GET /v1/ops/metrics` 读取，告警通过 `GET /v1/ops/alerts` 查询。
- `pay_switch`（按渠道/场景止损开关）与 L0~L3 降级编排未实现；`40002 RISK_REJECTED`、`50003 PROCESSING` 只定义未使用。
- 数据库为 H2（`ddl-auto=update`），未提供 MySQL + Flyway 迁移脚本。
- 渠道 HTTP 超时目前是适配器内常量（建连 5s、账单下载 60s），未做配置化。

## 8. 安全约定

- **密钥与证书不入库**：`.gitignore` 排除 `*.pem/*.key/*.p12/*.pfx/*.jks/*.keystore/*.cer/*.crt/*.der/*.p8`、`local.properties`、`application-local*.yml`、`.env*`；仓库内的 `application.yml` 只有空口令与环境变量占位。
- **客户端不持有签名私钥**。`X-Signature` 需要调用方私钥，而小程序/APK/H5 都无法安全保存私钥，因此只有两条路径：本地联调关闭验签（仅 `X-Timestamp` + nonce 防重放兜底），或商户自建**代签服务**（私钥只在服务端）。设备鉴权（设备证书/指纹）未实现，`X-App-Id` 只是归属标识，不是身份认证。
- **回调方向是强校验**：微信 APIv3 平台证书/公钥、支付宝 RSA2、mock HMAC 三者在 `parseNotify` 内无条件验签，失败返回 `30002` 且不落业务；另有来源 IP 白名单（精确 IP 与 CIDR）作为第二道闸。
- 本地运行产生的 H2 库、渠道账单、日志都在 `backend/data/`、`*.log`，已被忽略，不要手工提交。
