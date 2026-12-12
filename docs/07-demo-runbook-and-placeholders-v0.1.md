# 三端支付 Demo 运行说明与占位配置清单（v0.1）

| 项 | 内容 |
| --- | --- |
| 文档编号 | 07 |
| 编写日期 | 2026-12-12 |
| 适用范围 | `apps/android`、`apps/wechat-miniprogram`、`apps/alipay-miniprogram`、`backend/mock-gateway` |
| 上游依据 | `01-payment-requirements-v0.1.md`（§2.5 契约、§2.10 密钥）、`02-unified-payment-api-v0.1.md`（P1/P2/P3/P4/P14） |
| 各端测试方案 | Android → `04-android-app-integration-test-plan-v0.1.md`；微信小程序 → `05-...`；支付宝小程序 → `06-...` |

---

## 1. 目录结构

```
rilapay/
├── apps/                              # 客户端支付测试代码（按端分目录，全英文小写）
│   ├── android/                       # Android App（微信 OpenSDK + 支付宝 App SDK）
│   │   └── app/src/main/java/com/rilapay/demo/...
│   ├── wechat-miniprogram/            # 微信小程序（wx.requestPayment）
│   ├── alipay-miniprogram/            # 支付宝小程序（my.tradePay）
│   └── check-unified-api.mjs          # 约束自检：禁止渠道专属业务路径
├── backend/                           # 服务端（不含客户端代码）
│   ├── pom.xml, src/...               # 统一支付服务（Spring Boot，另行维护）
│   └── mock-gateway/                  # 可切换的 Stub 网关（Node，零依赖）
│       ├── server.js
│       ├── dev-console.html           # 联调控制台：模拟支付成功/关单
│       └── smoke-test.mjs             # 契约冒烟测试（19 项）
└── docs/
    ├── 01-payment-requirements-v0.1.md
    ├── 02-unified-payment-api-v0.1.md
    ├── 04-android-app-integration-test-plan-v0.1.md
    ├── 05-wechat-miniprogram-integration-test-plan-v0.1.md
    ├── 06-alipay-miniprogram-integration-test-plan-v0.1.md
    └── 07-demo-runbook-and-placeholders-v0.1.md
```

> `docs/03-*` 预留给服务端环境变量清单（`application.yml` 中已引用），由服务端工作项产出，本文不占用该编号。

---

## 2. 快速开始（5 分钟）

```powershell
# 1) 启动 Stub 统一支付网关（默认 http://127.0.0.1:8787）
node backend/mock-gateway/server.js

# 2) 另开一个终端：跑契约冒烟测试（19 项，覆盖 P1/P2/P3/P14 与统一错误码）
node backend/mock-gateway/smoke-test.mjs

# 3)（可选）启动联调控制台，浏览器打开后点「模拟支付成功」
start http://127.0.0.1:8787/

# 4) 约束自检：客户端不得出现渠道专属业务路径
node apps/check-unified-api.mjs
```

预期结果：

- 冒烟测试输出 `PASS=19 FAIL=0`；
- 约束自检输出 `PASS 扫描 N 个客户端文件，未发现渠道专属业务路径。`

Stub 支持的环境变量：

| 变量 | 默认 | 用途 |
| --- | --- | --- |
| `PORT` | `8787` | 监听端口 |
| `ALLOW_STUB_SIGN` | `true` | 设为 `false` 后只接受真实 RSA 签名（本地无法验签，会全量 `40001`，仅用于验证签名拦截） |
| `WX_MINI_APPID` / `WX_APP_APPID` | 占位 | 响应 `channelParams.appId` |
| `WX_MCHID` | `1900000000` | 响应 `channelParams.partnerId` |
| `DISABLED_SCENES` | 空 | 如 `WECHAT:MINI_PROGRAM,ALIPAY:APP`，用于验证 P14 降级与按钮置灰（`30004`） |

Stub 提供的模拟能力（非契约接口，仅供联调）：

| 能力 | 方式 |
| --- | --- |
| 模拟支付成功 | `POST /v1/dev/payments/{outTradeNo}/settle` body `{"status":"PAID"}` |
| 模拟关单 | 同上，`{"status":"CLOSED"}` |
| 模拟渠道超时 / 未开通 / 限流 | 请求头 `X-Dev-Simulate: 30003 \| 30004 \| 40003` |
| 模拟慢响应 | 请求头 `X-Dev-Latency-ms: 5000` |
| 订单列表 / 清空 | `GET /v1/dev/payments`、`POST /v1/dev/reset` |

---

## 3. 三端配置切换（stub → 真实服务）

### 3.1 统一原则

| 项 | stub | 真实环境 |
| --- | --- | --- |
| 基地址 | `http://127.0.0.1:8787/v1`（Android 模拟器用 `http://10.0.2.2:8787/v1`） | 本地后端 `http://10.0.2.2:8080/v1`（Android）/ `https://<域名>/v1` |
| 签名 | `STUB` 占位签名 | 服务端关闭验签（`RILAPAY_API_SIGNATURE_ENABLED=false`）或启用代签服务 |
| channelParams | 占位值 | 真实渠道返回（由服务端适配层生成） |
| 商户参数 | 无需 | 服务端环境变量注入（`WECHAT_*` / `ALIPAY_*`） |

### 3.2 各端改动点

| 端 | 文件 | 要改的字段 |
| --- | --- | --- |
| Android | `apps/android/app/build.gradle` | `PAY_BASE_URL`（debug/release）、`WECHAT_APP_ID`、`applicationId` |
| Android | `apps/android/app/src/main/java/com/rilapay/demo/AppConfig.kt` | `SIGN_MODE`、`SIGN_SERVICE_URL` |
| Android | `apps/android/app/src/main/res/xml/network_security_config.xml` | 真机局域网 IP 需加入 domain 列表（生产改为纯 HTTPS） |
| 微信小程序 | `apps/wechat-miniprogram/config/index.js` | `ENV`、`PRESETS.prod.baseUrl`、`appId`、`openId` |
| 微信小程序 | `apps/wechat-miniprogram/project.config.json` | `appid` |
| 微信小程序 | 微信公众平台 | `request` 合法域名 = 统一支付服务域名 |
| 支付宝小程序 | `apps/alipay-miniprogram/config/index.js` | `ENV`、`PRESETS.prod.baseUrl`、`appId` |
| 支付宝小程序 | 小程序后台 | httpRequest 合法域名 = 统一支付服务域名 |

> 服务端 `rilapay.channel-mode` 支持 `auto` / `mock` / `real`：`auto` 下按渠道配置齐全度决定走真实渠道还是 mock，缺密钥时**不阻塞启动**，但该渠道会回落 mock。这与本文的「先跑通端内流程」目标一致。

---

## 4. 三端调用的统一接口对照

| 编号 | 方法/路径 | Android | 微信小程序 | 支付宝小程序 |
| --- | --- | --- | --- | --- |
| P1 | `POST /v1/payments` | `UnifiedPayClient.createPayment` | `api.createPayment` | `api.createPayment` |
| P2 | `GET /v1/payments/{no}` | `queryPayment` | `queryPayment` | `queryPayment` |
| P3 | `POST /v1/payments/{no}/close` | `closePayment` | `closePayment` | `closePayment` |
| P14 | `GET /v1/capabilities` | `capabilities` | `getCapabilities` | `getCapabilities` |

| 端 | 场景枚举 | 拉起方式 | 消费的 `channelParams` |
| --- | --- | --- | --- |
| Android 微信 | `WECHAT` + `APP` | 微信 OpenSDK `PayReq` | `appId` `partnerId` `prepayId` `package` `nonceStr` `timeStamp` `sign` |
| Android 支付宝 | `ALIPAY` + `APP` | 支付宝 SDK `PayTask.payV2` | `orderStr` |
| 微信小程序 | `WECHAT` + `MINI_PROGRAM` | `wx.requestPayment` | `appId` `timeStamp` `nonceStr` `package` `signType` `paySign` |
| 支付宝小程序 | `ALIPAY` + `MINI_PROGRAM` | `my.tradePay` | `tradeNo` |

未实现（不在本次交付范围）：P5~P13（退款、退款查询、回调接收、对账）。这些属于服务端职责，端侧只展示状态。

---

## 5. 占位配置总表（全部需替换）

| 类别 | 占位值 | 出现位置 | 缺失时行为 |
| --- | --- | --- | --- |
| 微信开放平台移动应用 AppID | `wxPLACEHOLDER0000001` | Android `build.gradle` / `AppConfig.kt` | 拉起微信失败（`sendReq=false` / `errCode=-1`） |
| 微信小程序 AppID | `wxPLACEHOLDER0000000` | `project.config.json`、小程序 `config/index.js`、Stub 环境变量 | 真机无法预览；`30005` |
| 微信商户号 | `1900000000` | Stub `WX_MCHID`；服务端 `WECHAT_MCH_ID` | 渠道下单失败/`30004` |
| 微信 APIv3 密钥、商户证书 | 空 | 服务端环境变量 | `30002`；回调无法解密 |
| 支付宝小程序 APPID | `2021PLACEHOLDER0000` | 支付宝小程序 `config/index.js` | 无法真机预览 |
| 支付宝应用 APPID、应用私钥、支付宝公钥、seller_id | 空 | 服务端环境变量 | `30002` / 收银台参数错误 |
| Android 包名 | `com.rilapay.demo` | `app/build.gradle` | 与开放平台不一致 → 微信拒绝拉起 |
| 应用签名 MD5 | 未提供 | 微信/支付宝开放平台登记 | 渠道校验失败 |
| `openId` | `oSTUB_OPENID_DEMO_0001` | 微信小程序 `config/index.js` | 真实渠道 `30005` |
| 统一支付服务地址 | `http://127.0.0.1:8787/v1` 等 | 三端配置 | `50002` 网络不可达 |
| 回调地址 | 空 | 服务端 `WECHAT_NOTIFY_URL` / `ALIPAY_NOTIFY_URL` | 订单长期 `PAYING`，只能靠 P2/对账 |
| 客户端签名 | `STUB` | 三端 signer | 生产环境必须改为服务端关验签或代签服务 |

---

## 6. 阻塞点汇总（缺配置/缺资质，不伪造）

| 编号 | 阻塞点 | 影响 | 需用户提供 | 归属文档 |
| --- | --- | --- | --- | --- |
| B1 | Stub 只返回占位 `prepayId/paySign/orderStr/tradeNo` | 端内链路可跑通，但无法拉起真实收银台 | 真实服务地址 + 商户参数 | 本文 §3 |
| B2 | 真实统一支付服务域名未定 | 无法切生产 | HTTPS 域名（或本地 8080） | 本文 §3 |
| B3 | 契约 1.7 要求调用方私钥签名，客户端不能持有私钥 | 端侧无法生成真实 `X-Signature` | 选择「服务端关验签」或「代签服务地址」 | 01 §2.10 |
| B4 | 微信开放平台移动应用未创建/未审核 | 微信 APP 支付真机不可用 | AppID、包名、签名 MD5、商户号与绑定 | 04 §2/§8 |
| B5 | 支付宝移动应用未上线/未签约 | 支付宝 APP 支付真机不可用 | APPID、密钥、seller_id、签约状态 | 04 §2/§8 |
| B6 | 微信小程序未认证/未备案/未绑定商户号 | 小程序真机不可用 | 小程序 AppID、备案号、体验成员 | 05 §2/§8 |
| B7 | 支付宝小程序未认证/未签约/未上架 | 小程序真机不可用 | 小程序 APPID、签约状态、体验成员 | 06 §2/§8 |
| B8 | 回调地址未就绪 | 支付成功状态依赖查询补偿 | 公网 HTTPS 回调地址 | 04 §3.3 |
| B9 | 微信 APIv3 无沙箱 | 微信侧验收必须真金 | 小额测试预算 + 退款审批 | 01 §4.2 |
| B10 | `openId` 必填口径 | 契约 2.1 把 `openId` 列为 MINI_PROGRAM/JSAPI 必填，实际仅微信需要 | 建议接口文档 v1.0 明确按渠道区分 | 02 §5 待确认 |
| B11 | 用户仅有安卓真机 | iOS App 支付未验证 | 如需要 iOS，另补设备与 Universal Link | 04 §7 |

---

## 7. 已知限制（Demo 边界，避免误判为缺陷）

| 限制 | 说明 | 生产建议 |
| --- | --- | --- |
| 无支付结果持久化 | 杀进程后需重新下单才能查询 | 启动时按用户拉取未完成订单，再 P2 |
| 无退款入口 | 端侧只展示 `REFUNDED` / `REFUNDING` | 退款走服务端 + 双人复核 + 审计 |
| 无回调接收 | 端侧不接收平台通知 | 由服务端 P8/P9 处理 |
| Stub 不做验签 | `ALLOW_STUB_SIGN=true` | 生产必须开启验签或使用代签 |
| 金额由端侧输入 | Demo 为便于测试，金额在页面输入 | 生产金额必须由服务端按订单计算（01 §2.5.3） |
| 未接入 P4/P5~P13 | 端侧只用 P1/P2/P3/P14 | 按业务补客服查询、对账展示 |
| 支付宝沙箱未接入 | 对齐服务端配置即可（`ALIPAY_SANDBOX`） | 沙箱仅功能自测，上线前必须真金验收 |

---

## 8. 验证记录（本次交付已执行）

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| Stub 契约冒烟 | `node backend/mock-gateway/smoke-test.mjs` | PASS=19 / FAIL=0（P14、P1 幂等、P2、P3、`10002/10003/20001/30003/30004/30005`） |
| 端侧 JS 语法 | `node --check`（三端 `.js` 全量） | 全部通过 |
| 渠道路径约束 | `node apps/check-unified-api.mjs` | PASS（无 `/wechat/`、`/alipay/`、`pay/transactions`、`alipay.trade.*`、`mchid`） |
| Android 编译 | `.\gradlew.bat :app:assembleDebug --offline`（`apps/android`） | **PASS**：`BUILD SUCCESSFUL`，产物 `app/build/outputs/apk/debug/app-debug.apk`（3.5 MB，`package=com.rilapay.demo`，minSdk 23 / targetSdk 34） |
| Kotlin 注释配对 | `node apps/android/scripts/check-kotlin-comments.mjs` | PASS（7 个 `.kt`，0 失败；Kotlin 块注释可嵌套，注释里写 `/wechat/**` 会导致 Unclosed comment） |
| 三端真机支付 | 需要资质与真机 | **未执行**（阻塞点 B4~B7） |

> 未执行的项不得在验收记录中标记为通过。
