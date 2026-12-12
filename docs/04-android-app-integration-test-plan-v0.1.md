# Android App 支付接入与真机测试方案（v0.1）

| 项 | 内容 |
| --- | --- |
| 文档编号 | 04 |
| 状态 | Draft，待真机与资质补齐后转 v1.0 |
| 编写日期 | 2026-12-12 |
| 上游依据 | `01-payment-requirements-v0.1.md`（§1.2 S1/S2、§1.3、§2.4、§2.5、§3.3、§3.4、§4）、`02-unified-payment-api-v0.1.md`（P1/P2/P3/P4/P14、channelParams、错误码） |
| 演示代码 | `apps/android`（Kotlin，包名占位 `com.rilapay.demo`） |
| 适用端 | Android 自研 App（微信 APP 支付 + 支付宝 APP 支付） |
| 优先级说明 | 用户当前仅具备 Android 真机，本文为三端中唯一可先做真机验收的端 |

---

## 0. 阅读前提

1. **端侧只调统一接口**：客户端只请求 `/v1/payments`、`/v1/payments/{no}`、`/v1/payments/{no}/close`、`/v1/capabilities`。微信 `prepay_id`、支付宝 `orderStr` 一律由服务端在 `data.payment.channelParams` 中下发，端侧不拼接、不解析渠道协议（01 §2.5.1）。
2. **SDK 回执不是支付结果**：微信 `errCode`、支付宝 `resultStatus` 只决定「是否回到商户页并开始查询」，订单状态以 P2 查询（`refresh=true`）与服务端回调为准（01 §2.4、§2.7）。
3. **不伪造配置**：文内所有 AppID、商户号、包名、签名、服务地址均为占位值。缺配置时的行为在 §4、§8 明确写出，请按 §9 清单提供真实值后替换。
4. 本文所有平台后台路径与错误码以官方最新文档为准（支付平台改版频繁），真机验收前必须复核。

---

## 1. 端内实现（代码结构与调用链）

### 1.1 文件职责

| 文件 | 职责 |
| --- | --- |
| `apps/android/app/src/main/java/com/rilapay/demo/MainActivity.kt` | 商户页：P14 能力渲染、P1 下单、按渠道拉起 SDK、P2 轮询、P3 关单、日志 |
| `.../pay/UnifiedPayClient.kt` | 唯一 HTTP 出口：公共头、签名注入、统一包络解析、错误码抛出 |
| `.../pay/Signer.kt` | 签名适配：`StubSigner`（联调）/ `HttpSignServiceSigner`（生产代签） |
| `.../pay/ErrorCodes.kt` | 统一错误码 → 文案与可重试性（01 §2.5.6，不新增码） |
| `.../pay/PaymentModels.kt` | `Payment` / `QueryResult` / `Capability`，金额分↔元定点换算 |
| `.../pay/PayReturnBus.kt` | 微信 SDK 回执总线（只做「已返回」信号） |
| `.../wxapi/WXPayEntryActivity.kt` | 微信支付回调页（路径与类名固定，不可改包） |
| `.../AppConfig.kt` | 全部端侧配置集中点（基地址、签名模式、AppID、超时、轮询参数） |

### 1.2 支付时序（两端一致，仅启停 SDK 不同）

```
商户页(MainActivity)
  │ ① GET /v1/capabilities             ← P14，决定按钮可用性（不出现死按钮）
  │ ② POST /v1/payments                ← P1，返回 channelParams
  ├── WECHAT：WXAPIFactory 注册 + PayReq → 拉起微信
  └── ALIPAY：PayTask.payV2(orderStr)  → 拉起支付宝
  │ ③ 渠道返回（微信 WXPayEntryActivity / 支付宝 payV2 回调）
  │ ④ GET /v1/payments/{no}?refresh=true  ← P2 轮询，2s 一次，最多 45 次
  │ ⑤ 展示 PAID / CLOSED / PAYING，并按状态决定是否继续轮询
  │ ⑥ 用户取消 → POST /v1/payments/{no}/close ← P3（含渠道关单）
```

### 1.3 关键实现约束

| 约束 | 代码落点 | 原因 |
| --- | --- | --- |
| 不出现 `/wechat/**`、`/alipay/**` | 全仓自检脚本 `apps/check-unified-api.mjs` | 01 §2.5.1 单一入口 |
| P1 不自动重试 | `UnifiedPayClient.createPayment` | 结果未知时重发会产生重复渠道单 |
| P2 失败按 `retryable` 处理 | `ErrorCodes` + `onQueryError` | `30003/50002/40003` 可退避，`20001` 不可重试 |
| 金额只用整数分 | `parseAmountFen()` + `Money` | 契约 1.5 禁止浮点比较 |
| 微信回调 Activity 路径固定 | `com.rilapay.demo.wxapi.WXPayEntryActivity` | 微信 SDK 硬约定，改名收不到回调 |
| Android 11+ 包可见性 | `AndroidManifest.xml` 的 `<queries>` | 否则 `isWXAppInstalled()` 恒 false |

---

## 2. AppID 与绑定关系（必须逐项闭环）

| # | 项 | 端侧/服务端占位字段 | 绑定关系（缺一不可） | 缺失时的现象 |
| --- | --- | --- | --- | --- |
| 1 | 微信开放平台**移动应用** AppID | `BuildConfig.WECHAT_APP_ID` = `wxPLACEHOLDER0000001` | 与「包名 + 应用签名 MD5」在开放平台登记一致 | 拉起微信失败（`sendReq=false` 或 `errCode=-1`） |
| 2 | 微信支付**商户号** | 服务端 `WECHAT_MCH_ID` = `1900000000`（占位） | 与 #1 的 AppID 完成绑定（商户平台 → 经营场景管理 / AppID 授权） | 下单返回 `30004`（未开通 APP 支付）或渠道报「appid 与 mchid 不匹配」 |
| 3 | APP 支付产品权限 | 服务端开通状态 | 商户平台 → 产品中心 → APP 支付 | `30004`，收银台应隐藏微信入口 |
| 4 | 商户 API 证书 + APIv3 密钥 | `WECHAT_MERCHANT_SERIAL_NUMBER`、`WECHAT_MERCHANT_PRIVATE_KEY_PATH`、`WECHAT_API_V3_KEY` | 仅服务端持有，**不得**进入 APK | `30002`（签名/证书错误）；回调无法解密 |
| 5 | 支付宝开放平台**移动应用** APPID | 服务端 `ALIPAY_APP_ID`（端侧无需） | 应用类型必须为「移动应用」，且包名 + 应用签名与之登记一致 | `orderStr` 为空或拉起后报「订单参数有误」 |
| 6 | 支付宝应用密钥 | `ALIPAY_APP_PRIVATE_KEY` + `ALIPAY_PUBLIC_KEY` | 应用私钥签名，**支付宝公钥**验签（勿用应用公钥） | `30002` / 支付宝 `4000` |
| 7 | APP 支付签约 + 应用上线 | 开放平台产品中心 | 签约「APP 支付」，应用状态为已上线 | 下单 `30004`；支付宝返回「卖家未开通该产品」 |
| 8 | 支付宝商家账号（seller_id） | `ALIPAY_SELLER_ID` | 与 APPID 主体一致，绑对公结算账户 | 回调校验失败、资金无法结算 |
| 9 | 统一支付服务地址 | `BuildConfig.PAY_BASE_URL` | 与 §8 服务端实现一致，HTTPS（生产） | 网络错误 / HTTP 404 |

> 结论：Android 端**没有**「支付目录」「授权回调域」这类配置；这两项属于微信网页/公众号 JSAPI 与 H5 场景。App 支付的关键是 **包名 + 应用签名 + AppID + 商户号绑定**。

---

## 3. 后台配置清单（Android 专项）

### 3.1 微信侧

| 配置项 | 位置 | 是否 Android 必需 | 说明 |
| --- | --- | --- | --- |
| 移动应用创建并**审核通过** | 微信开放平台 → 管理中心 → 移动应用 | 是 | 认证费约 300 元/年（以官方为准） |
| **应用包名** | 移动应用 → 开发信息 | 是 | 必须等于 `applicationId`，Demo 占位 `com.rilapay.demo` |
| **应用签名（MD5）** | 同上 | 是 | 必须是**正式签名**的 MD5，Debug 签名无效 |
| APP 支付权限 | 微信支付商户平台 → 产品中心 | 是 | 需人工审核 |
| 商户号 ↔ AppID 绑定 | 商户平台 → 经营场景管理 / AppID 授权 | 是 | 需 AppID 管理员确认 |
| APIv3 密钥 + 商户 API 证书 | 商户平台 → API 安全 | 是（服务端） | 仅服务端使用 |
| 支付回调 notify_url | 服务端配置 | 是（服务端） | 公网 HTTPS，Android 端不配置 |
| JSAPI 支付授权目录 / 网页授权域名 / H5 域名 | 商户平台 | **否** | 属公众号/网页/H5 场景，见 01 §2.4 |

### 3.2 支付宝侧

| 配置项 | 位置 | 是否 Android 必需 | 说明 |
| --- | --- | --- | --- |
| 移动应用创建 + 审核**上线** | 支付宝开放平台 → 控制台 | 是 | 未上线不可用于生产 |
| 应用包名 + 应用签名（MD5） | 应用信息 → 开发设置 | 是 | 与安装包实际签名一致 |
| 接口加签方式 RSA2 | 开发设置 → 接口加签 | 是（服务端） | 公钥模式或证书模式**二选一**，不可混用 |
| 签约「APP 支付」 | 产品中心 → 产品签约 | 是 | 需营业执照、场景说明 |
| 商家账号 + 对公结算账户 | 商家中心 | 是 | 主体一致 |
| 应用网关 / 授权回调地址 | 开发设置 | 否（App 支付不需要） | 属网页/小程序回跳场景 |
| 服务器域名白名单 | — | 不适用 | Android 无平台级域名白名单；生产要求 HTTPS，见 §3.3 |

### 3.3 自建服务与网络

| 项 | 要求 | 说明 |
| --- | --- | --- |
| 统一支付服务 | HTTPS + 证书有效；`/v1` 前缀 | 生产必须 HTTPS；stub 联调可 HTTP，但仅限本地/局域网 |
| 回调地址 | 公网可达、HTTPS、验签通过后 300ms 内应答 | 微信 APIv3 与支付宝 notify_url 各一个 |
| 域名备案 | 服务域名建议与收款主体一致 | App 支付本身不校验网页域名，但回调与后续 H5 场景需要 |
| 签名策略 | 生产不得在 APK 内放私钥 | 见 §8 阻塞点 B3 |

---

## 4. 占位配置对照表（改哪里、缺了会怎样）

| 配置 | 文件/字段 | 当前占位值 | 缺配置时的行为 | 需用户提供 |
| --- | --- | --- | --- | --- |
| 服务基地址 | `app/build.gradle` → `buildConfigField PAY_BASE_URL`（debug/release 各一份） | `http://10.0.2.2:8787/v1` | 请求失败 → 界面显示 `50002 网络不可达`，能力区提示查询失败 | 生产/测试统一支付域名 |
| 微信 AppID | `buildConfigField WECHAT_APP_ID` + `AppConfig.WECHAT_APP_ID` | `wxPLACEHOLDER0000001` | `sendReq` 返回 false 或微信侧 `errCode=-1` | 开放平台移动应用 AppID |
| 包名 | `app/build.gradle` → `applicationId` | `com.rilapay.demo` | 与开放平台不一致 → 微信拒绝拉起 | 正式包名 |
| 应用签名 | keystore（本地） | 未提供 keystore | 无法生成可用 MD5，微信必然拒绝 | 正式 keystore + 口令（仅你本地保存） |
| 签名模式 | `AppConfig.SIGN_MODE` | `stub` | `signService` 且未配置 URL → 请求前抛出「签名服务未配置」 | 代签服务方案 |
| 代签服务地址 | `AppConfig.SIGN_SERVICE_URL` | 空 | 同上（不发起业务请求） | BFF/代签服务地址 |
| 支付宝 APPID/密钥 | 服务端环境变量 `ALIPAY_APP_ID` 等 | 空 | 服务端回落 mock 渠道或返回 `30004` | 支付宝应用与密钥 |
| 微信商户号/密钥 | 服务端 `WECHAT_MCH_ID` 等 | 空 | 同上 | 商户号、证书、APIv3 密钥 |
| 回调地址 | 服务端 `WECHAT_NOTIFY_URL` / `ALIPAY_NOTIFY_URL` | 空 | 回调不到账，只能靠 P2 补偿/对账 | 公网 HTTPS 地址 |

> 安全红线：私钥、APIv3 密钥、keystore 口令**只在你本地与服务端密钥管理系统**，不得提交到仓库（01 §2.10）。

---

## 5. 编译与真机调试步骤

### 5.1 环境准备

| 项 | 要求 |
| --- | --- |
| JDK | 17（本机已验证 `java 17.0.16`） |
| Gradle | 使用仓库内 wrapper：`apps/android/gradle/wrapper/gradle-wrapper.properties` 已固定 `gradle-8.14.5-bin`（AGP 8.5.2 不支持 Gradle 9.x，勿改回 9.x） |
| Android SDK | compileSdk 34、minSdk 23；`apps/android/local.properties` 的 `sdk.dir` 指向本机 SDK（该文件已在 `.gitignore` 中忽略，换机需重新生成） |
| 手机 | Android 6.0+，已安装微信与支付宝；开启开发者模式 + USB 调试 |
| 网络 | 手机与开发机同一局域网，或使用 `adb reverse` |

命令行构建（已在本机验证通过，可离线）：

```powershell
cd e:\rilapay\apps\android
.\gradlew.bat :app:assembleDebug --offline --console=plain
```

产物：`apps/android/app/build/outputs/apk/debug/app-debug.apk`（约 3.5 MB，`package=com.rilapay.demo`，`minSdk 23 / targetSdk 34`）。

> 若在 Android Studio 同时构建时出现 `Unable to delete directory ... mergeDebugResources` / `New files were found`：属于 Studio 的 Gradle 守护进程或安全软件锁定 `app/build` 的竞态，不是代码问题。处理方式任选其一：关闭 Studio 的正在运行的构建后重试、执行 `.\gradlew.bat clean`、或把工程复制到独立目录构建（本次验证即在独立副本中先行通过）。

### 5.2 首次真机跑通（stub 环境，先验证端内流程）

1. 启动本地 stub 网关（契约与真实服务一致，见 `07-demo-runbook-and-placeholders-v0.1.md`）：

   ```powershell
   node backend/mock-gateway/server.js
   ```

2. 建立端口转发（推荐，避免局域网 IP 变动）：

   ```powershell
   adb reverse tcp:8787 tcp:8787
   ```

   若不用 `adb reverse`：把 `PAY_BASE_URL` 改为 `http://<开发机局域网IP>:8787/v1`，并把该 IP 加入 `app/src/main/res/xml/network_security_config.xml` 的 domain 列表（否则报 `CLEARTEXT communication not permitted`）。

3. 用 Android Studio 打开 `apps/android`，等待 Gradle 同步（首次需联网拉取微信/支付宝 SDK）。
4. 手机安装并运行 App，点击「刷新可用支付方式（P14）」，应显示 `WECHAT · APP支付 → 可用` 与 `ALIPAY · APP支付 → 可用`。
5. 金额保持 `0.01`，点「微信支付」：预期「下单成功，然后拉起微信失败」——因为 stub 返回的是占位 `prepayId/sign`。日志区应出现 `P1 OK status=PAYING nextAction=SDK`，这证明端内链路与契约对接正确（阻塞点 B1）。
6. 打开 `http://127.0.0.1:8787/` 联调控制台，对刚生成的订单点「模拟支付成功」；App 内点「重新查询（P2）」，状态应变为 `支付成功` 且 `实收金额 0.01 元`。
7. 点「关闭订单（P3）」可验证关单链路（未支付订单）。

### 5.3 切到真实渠道（资质齐备后）

1. 在 `app/build.gradle` 把 `PAY_BASE_URL` 改为真实统一支付服务（HTTPS）。
2. 填入真实 `WECHAT_APP_ID`，并把 `applicationId` 改为与开放平台一致的正式包名。
3. 用正式 keystore 签名打包（签名必须与开放平台登记的 MD5 一致）。
4. 服务端注入真实商户参数（`WECHAT_MCH_ID`、证书、APIv3 密钥、`ALIPAY_APP_ID`、应用私钥/支付宝公钥），并把 `RILAPAY_CHANNEL_MODE` 切到 `real`。
5. 生产构建移除/收紧 `network_security_config.xml`（仅保留 HTTPS）。
6. 按 §6 走完整支付 → 返回 → 结果确认，再按 §7 做真金用例。

### 5.4 取应用签名 MD5（开放平台必填）

```powershell
keytool -list -v -keystore release.jks -alias <你的别名> -storepass <口令>
```

输出中 `MD5:` 字段去掉冒号、转小写后填入开放平台（支付宝同样用 MD5，微信开放平台按页面要求填写）。**Debug 与 Release 签名不同**，必须用实际上架包的签名。

---

## 6. 支付成功后如何回到商户页并做结果确认

### 6.1 微信 APP 支付

1. 用户在微信收银台完成/取消支付，微信回调已注册的 `WXPayEntryActivity`。
2. `onResp()` 只在 `resp.type == COMMAND_PAY_BY_WX` 时把 `resp.errCode` 写入 `PayReturnBus`，随后 `finish()`。
3. 回到 `MainActivity.onResume()`：读走总线事件 → 记录日志 → 立即启动 P2 轮询。
4. `errCode` 只需区分三种提示，**不得直接判成功**：

| errCode | 含义 | 端侧动作 |
| --- | --- | --- |
| 0 | 用户完成支付 | 启动 P2；`PAID` 才展示成功 |
| -1 | 支付失败（多为签名/包名/绑定问题） | 启动 P2；未支付则展示失败与排查提示 |
| -2 | 用户取消 | 启动 P2；可引导重新支付或 P3 关单 |

### 6.2 支付宝 APP 支付

1. `PayTask.payV2(orderStr, true)` 在**子线程**执行，返回 `resultStatus`。
2. 回到主线程后启动 P2；`resultStatus` 仅作提示：

| resultStatus | 含义 | 端侧动作 |
| --- | --- | --- |
| 9000 | 支付成功（客户端） | P2 确认后才算成功 |
| 8000 | 处理中 | 继续轮询（可放宽到 30~60s） |
| 4000 | 失败 | P2 确认；展示失败原因 |
| 6001 | 用户取消 | P2 确认；可 P3 关单 |
| 6002 | 网络异常 | P2 确认；提示重试 |
| 5000 | 重复请求/结果未知 | **不要重复下单**，先 P2 |

### 6.3 结果确认的边界情况（必须有产品话术）

| 场景 | 端侧表现 | 处理建议 |
| --- | --- | --- |
| 支付成功但 P2 仍 `PAYING` | 显示「支付确认中」，继续轮询至 90s | 服务端回调/补偿最终纠正；提供「重新查询」 |
| P2 返回 `stale=true` | 展示本地状态并提示「渠道暂不可用」 | 不作为失败，稍后重查（契约 2.2） |
| 用户支付后杀进程 | 重开 App 后需要重新拉取订单 | Demo 未做订单恢复接口，属已知限制；生产应在启动时按用户拉取未完成订单再 P2 |
| 断网/超时（`50002/30003`） | 显示错误码与 traceId | 先查单，禁止盲目重发 P1 |
| 关单后收到支付成功 | 服务端进入 `payment.abnormal` | 端侧展示异常提示并引导客服（Demo 未实现，属服务端职责） |
| 轮询超时 | 显示「轮询结束」并提供手动查询 | 避免无限轮询打爆限流（单订单 2 QPS） |

---

## 7. 真实测试方案（Android）

### 7.1 前置资质（缺任何一项都只能停在 stub）

| # | 前置条件 | 用途 | 现状 |
| --- | --- | --- | --- |
| P1 | 营业执照 + 对公账户（户名一致） | 商户号与结算 | 待用户提供 |
| P2 | 微信开放平台**移动应用**审核通过（包名 + 签名 MD5） | 微信 APP 支付 | 待用户提供 |
| P3 | 微信支付商户号 + APP 支付权限 + AppID 绑定 | 微信收款 | 待用户提供 |
| P4 | 支付宝开放平台**移动应用**上线 + 签约「APP 支付」 | 支付宝 APP 支付 | 待用户提供 |
| P5 | 支付宝应用密钥（应用私钥 + 支付宝公钥） | 服务端签名 | 待用户提供 |
| P6 | 正式 keystore 与实际签名 MD5 | 渠道校验安装包身份 | 待用户提供 |
| P7 | 公网 HTTPS 回调地址 | 支付/退款通知 | 待用户提供 |
| P8 | 真金小额测试预算（建议 1~10 元）+ 退款审批 | 微信无沙箱，必须真金验收 | 待用户确认 |
| P9 | 安卓真机 + 已登录微信/支付宝 + USB 调试 | 唯一可先做的真机端 | 已具备 |

### 7.2 环境链路检查（先做，避免把网络问题误判为渠道问题）

| 步骤 | 操作 | 预期结果 | 失败排查 |
| --- | --- | --- | --- |
| 1 | `adb reverse tcp:8787 tcp:8787` 后 App 点 P14 | 显示两个渠道「可用」 | `50002`：检查网关是否启动、端口是否转发 |
| 2 | `curl http://127.0.0.1:8787/v1/capabilities` | 返回 `success=true, code=0` | 404 → 路径缺 `/v1` |
| 3 | 手机浏览器访问 `http://<局域网IP>:8787/` | 打开联调控制台 | 白屏 → 防火墙/不同网段 |
| 4 | 真实环境：手机浏览器访问服务 `https://<域名>/v1/capabilities` | 返回 JSON | 证书错误 → 校验证书链 |

### 7.3 微信 APP 支付用例

> 前置：P1~P3、P6~P9 齐备；`RILAPAY_CHANNEL_MODE=real`；金额先 0.01 元。

| 编号 | 用例 | 步骤 | 预期结果 | 常见报错与排查 |
| --- | --- | --- | --- | --- |
| A-01 | 正常支付 | 下单 → 拉起微信 → 支付 0.01 → 返回 | `errCode=0`；P2 在 5s 内 `PAID`，`paidAmount=1`，`channelTradeNo` 非空；服务端收到回调且验签通过 | 若 P2 一直 `PAYING`：查回调是否可达、`mchid/appid` 是否匹配、补偿任务是否开启 |
| A-02 | 用户取消 | 拉起后点返回/关闭 | `errCode=-2`；订单保持 `PAYING`；可 P3 关单成功 | 若关单后仍可支付 → 关单未调渠道接口 |
| A-03 | 拉起失败 | 用错误签名/未绑定 AppID 打包 | `sendReq=false` 或 `errCode=-1` | 依次核对：包名、签名 MD5、AppID、商户号绑定、APP 支付权限、`prepayId` 是否过期 |
| A-04 | 未安装微信 | 卸载微信后支付 | 提示「未安装微信」，不下单副作用可忽略 | `isWXAppInstalled=false` 且已装微信 → `AndroidManifest.xml` 缺 `<queries>` |
| A-05 | 重复点击 | 连点两次支付按钮 | 第二次复用同一 `outTradeNo` 的 `channelParams`（P1 幂等），不产生两笔渠道单 | 若生成两笔 → 端侧未复用订单号 |
| A-06 | 支付后杀进程 | 支付成功后立刻杀 App，重开 | 服务端已 `PAID`；端侧需重新拉订单再 P2（Demo 需手动重新下单，属已知限制） | 若服务端仍未 `PAID` → 回调丢失，查补偿 |
| A-07 | 弱网/断网 | 飞行模式点支付 | `50002` 或 `30003`；提示结果未知 | 恢复网络后先「重新查询」，不要重复下单 |
| A-08 | 渠道超时 | stub 注入 `X-Dev-Simulate: 30003` | 返回 `30003`，端侧提示「处理中」 | 真实环境对应渠道 5xx/超时，同样先查单 |
| A-09 | 产品未开通 | stub 关闭该场景 / 真实未开通 | `30004`，按钮应被 P14 置灰 | 若按钮可点 → P14 能力表与实际权限不一致 |
| A-10 | 关单后支付 | 关单成功后立即在旧收银台完成支付 | 服务端应产生 `payment.abnormal` 并转人工/自动退款 | Demo 无此展示，属服务端验收项 |

### 7.4 支付宝 APP 支付用例

| 编号 | 用例 | 步骤 | 预期结果 | 常见报错与排查 |
| --- | --- | --- | --- | --- |
| B-01 | 正常支付 | 下单 → 拉起支付宝 → 支付 0.01 → 返回 | `resultStatus=9000`；P2 `PAID`；服务端收到 `TRADE_SUCCESS` 通知且 `total_amount` 元→分后与订单一致 | `9000` 但未 `PAID`：验签用了应用公钥、`app_id`/`seller_id` 不匹配、金额字符串比较错误 |
| B-02 | 用户取消 | 收银台返回 | `resultStatus=6001`；订单仍 `PAYING` | 无 |
| B-03 | 支付失败 | 使用余额不足的沙箱/测试账号 | `resultStatus=4000`，P2 未支付；`channelCode` 保留原始码 | 用官方文档核对错误码；确认签约产品包含 APP 支付 |
| B-04 | 处理中 | 选择需要二次确认的支付方式 | `resultStatus=8000` → 继续轮询；最终以 P2 为准 | 若长时间 `PAYING`，查回调地址 |
| B-05 | 重复支付 | 对已 `PAID` 订单再次下单 | P1 返回 `20004 订单已支付`，不产生第二笔 | 端侧应直接跳成功页而非重试 |
| B-06 | 网络异常 | 飞行模式 | `resultStatus=6002` / `50002` | 恢复后先查询 |
| B-07 | 签名错误 | 应用私钥与服务端公钥不匹配 | `4000` 或服务端 `30002` | 重新导出 PKCS8 私钥；确认「公钥模式/证书模式」未混用 |
| B-08 | 沙箱验证 | `ALIPAY_SANDBOX=true` + 沙箱版支付宝 | 沙箱可完成支付，但**不代表生产**（风控/限额不同） | 沙箱仅余额支付；生产必须再做一次真金 |

### 7.5 退款与对账（属于端到端验收，不在 App Demo 内）

| 编号 | 用例 | 预期结果 |
| --- | --- | --- |
| C-01 | 服务端全额退款 | 用户原路到账；P2 查询 `status=REFUNDED` 或 `paidAmount-refundedAmount=0` |
| C-02 | 部分退款两次 | 累计退款 ≤ 实收；`refundedAmount` 正确递增 |
| C-03 | T+1 对账 | 平台账单笔数/金额与本地一致，差异为 0 或已闭环 |

> App 端 Demo 未提供退款入口（退款必须服务端 + 审批 + 审计，01 §1.4）。App 只做退款状态展示（`REFUNDED` / `REFUNDING`）。

### 7.6 真机取证要求

每条用例留存：录屏或截图（含订单号与状态）、`requestId`/`traceId`、服务端回调日志片段、渠道商户平台交易记录截图。验收标准参考 01 §4.7。

---

## 8. 阻塞点与需要用户提供的内容

| 编号 | 阻塞点 | 影响 | 解除方式 |
| --- | --- | --- | --- |
| B1 | Stub 返回占位 `prepayId/orderStr` | 无法拉起真实收银台，只能验证端内链路 | 提供服务地址与商户参数后走真实渠道 |
| B2 | 真实统一支付服务地址（HTTPS）未定 | 端侧无法切生产 | 提供域名；本地可先用 `http://10.0.2.2:8080/v1`（Spring Boot 后端） |
| B3 | 客户端签名私钥不能进 APK | `X-Signature` 无法端侧生成 | 二选一：①服务端关闭验签（`RILAPAY_API_SIGNATURE_ENABLED=false`，当前默认）；②提供代签服务并填 `SIGN_SERVICE_URL` |
| B4 | 微信移动应用未创建/未审核 | 微信 APP 支付不可用 | 提供 AppID、包名、签名 MD5，完成审核与商户号绑定 |
| B5 | 支付宝移动应用未上线/未签约 | 支付宝 APP 支付不可用 | 提供 ALIPAY_APP_ID、应用私钥/支付宝公钥、签约与上线 |
| B6 | 正式 keystore 与签名 MD5 | 渠道校验安装包身份 | 本地生成并仅在开放平台与本地保存 |
| B7 | 公网 HTTPS 回调地址 | 回调不到账，只能靠 P2 与对账 | 提供服务域名与证书 |
| B8 | 真金测试预算与退款审批 | 微信侧无法闭环验收（无沙箱） | 财务预留小额备用金，明确测试退款流程 |
| B9 | `openId` 与渠道口径差异 | 契约 2.1 把 `openId` 列为 MINI_PROGRAM/JSAPI 必填，实际仅微信需要；支付宝小程序用 `tradeNo` | 建议接口文档 v1.0 明确「按渠道区分必填」；Stub 已按渠道区分 |

---

## 9. 需用户填写清单（可直接照此回复）

```text
1) Android 正式包名：
2) 微信开放平台移动应用 AppID：
3) 微信支付商户号：
4) 应用签名 MD5（正式包）：
5) 支付宝开放平台 APPID：
6) 支付宝商家 seller_id：
7) 统一支付服务生产/测试域名（HTTPS）：
8) 回调地址（微信 / 支付宝）：
9) 客户端签名方案：□ 服务端关闭验签  □ 提供代签服务（地址：      ）
10) 真金测试预算与退款审批人：
```
