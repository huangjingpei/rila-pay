# 支付宝沙箱支付 / 退款 · 时序图、参数与异步机制详解

> 目标：把「谁在什么时刻、向谁发了什么请求、带了哪些参数、各自做了什么、异步和并行怎么收敛」讲到可落地。
> 环境：支付宝沙箱（`ALIPAY_SANDBOX=true`），APP 支付场景，资金虚拟。
> 关联文档：`15-alipay-sandbox-preparation.md`（准备工作）、`13-alipay-sandbox-before-prod.md`（沙箱坑）。
> 本文所有字段名、参数、状态均以项目真实代码为准（2026-12-15 核对）。

---

## 0. 参与角色（Swim Lane）

| 角色 | 简称 | 职责 |
|---|---|---|
| 用户 / 买家 | 用户 | 手机确认付款、输密码；在控制台点退款 |
| Android 客户端 | App | 查能力、下单、调支付宝 SDK 拉起收银台、**只读轮询**结果 |
| Vue3 运营控制台 | Console | 展示订单/退款/资金，发起退款、手动查单/重试 |
| Rilapay 服务端 | Server | 建单、签名、验签回调、状态机 CAS、退款、事件、补偿调度 |
| 支付宝开放平台网关 | 支付宝服务器 | 受理下单/查单/退款 API，推送异步通知 |
| 支付宝客户端沙箱版 | 沙箱钱包 | 展示收银台、用户付款、返回 `resultStatus` 给 App |
| H2 数据库 | DB | 存订单/退款单/回调记录/事件，状态与金额的唯一事实来源 |

**一个贯穿全文的核心认知**：SDK 回执（`resultStatus`）和客户端轮询都是「**观察**」，**不写订单状态**。
真正「**写入**」订单状态的只有**两条通道**：

- **通道一 · 异步回调（push，主路径）**：支付宝付款后主动推送 `POST /v1/notify/alipay`，服务端验签后经 `applyPaymentNotify` 落库。
- **通道二 · 主动查单（pull，兜底路径）**：服务端调 `alipay.trade.query`，经 `applyQueryResult` 按渠道结果纠偏。它有**两个触发源**——用户/控制台手动点「查单同步」（`refresh=true`）、定时补偿任务（`CompensationJob`，每 15s 扫超时订单）。

两个触发源**共用同一段写入逻辑**（`sync()` → `applyQueryResult()`），不是两条独立路径。
理解「**2 条通道 + 2 个触发源**」这个结构，下面的异步/并行设计才不会误读成「三条赛道赛跑」。

---

## 1. 支付时序图（含回调 + 查单 + 补偿兜底）

```mermaid
sequenceDiagram
    autonumber
    actor 用户
    participant App as Android App
    participant Server as Rilapay Server
    participant DB as H2 DB
    participant ALI as 支付宝服务器(沙箱网关)
    participant Wallet as 沙箱钱包 APP

    用户->>App: 点「用支付宝支付」0.10元
    App->>Server: GET /v1/capabilities
    Server-->>App: ALIPAY mode=SANDBOX
    Note over App: EnvUtils.setEnv(SANDBOX)<br/>拉起前弹窗确认沙箱钱包

    App->>Server: POST /v1/payments<br/>{channel=ALIPAY,scene=APP,amount=10,subject}
    Server->>Server: 参数校验/风控扫描/生成 outTradeNo
    Server->>DB: INSERT 订单 status=PAYING, expireAt=now+15min
    Server->>Server: 应用私钥签名 alipay.trade.app.pay<br/>(out_trade_no,total_amount=0.10,subject,<br/>product_code,time_expire,notify_url)
    Note over Server,ALI: sdkExecute 本地签名生成 orderStr，<br/>此步不发网络请求到支付宝
    Server-->>App: {outTradeNo, nextAction=SDK,<br/>channelParams.orderStr, channelMode=SANDBOX}
    Server->>DB: 保存 channelParams(JSON,含 orderStr)

    App->>Wallet: PayTask.payV2(orderStr, true) 拉起收银台
    Wallet-->>用户: 显示 0.10 元收银台
    用户->>Wallet: 输入支付密码确认
    Wallet->>ALI: 沙箱余额扣款(虚拟资金)
    ALI-->>Wallet: 扣款成功 trade_status=TRADE_SUCCESS
    Wallet-->>App: resultStatus=9000(仅提示,不作准)

    Note over Server: 通道一(回调)=主路径; 通道二(查单)=兜底<br/>两条通道独立收敛于 casPaid, 后到者见终态即放弃
    par 通道一：异步回调（主，服务端被动接收）
        ALI->>Server: POST /v1/notify/alipay<br/>(表单: sign/sign_type/app_id/trade_status/<br/>out_trade_no/total_amount/trade_no/notify_time)
        Server->>Server: CallbackGuard来源校验 → RSA2验签(支付宝公钥)<br/>→ 生成 eventId → claim幂等领取
        Server->>Server: applyPaymentNotify: 币种/金额/关单校验
        Server->>DB: casPaid PAYING→PAID, 写 channelTradeNo/paidAt
        Server->>DB: 写 payment.succeeded 事件 + 回调记录 PROCESSED
        Server-->>ALI: 200 "success"(确认,支付宝不再重推)
    and 通道二·触发源B1：手动查单（用户提供/控制台点「查询」refresh=true）
        Note over App: 自动轮询用 refresh=false，只查本地<br/>手动查询/控制台「查单同步」才 refresh=true
        App->>Server: GET /v1/payments/{no}?refresh=true
        Server->>ALI: alipay.trade.query(out_trade_no)
        ALI-->>Server: trade_status + total_amount + send_pay_date
        Server->>DB: applyQueryResult → casPaid 纠正为 PAID
        Server-->>App: {payment.status=PAID, stale=false}
    and 通道二·触发源B2：定时补偿（服务端每15s,自动;与B1同一方法）
        Server->>DB: scan 超时仍 PAYING 的订单(>120s)
        Server->>Server: sync() → alipay.trade.query → applyQueryResult
        Server->>ALI: alipay.trade.query(out_trade_no)
        ALI-->>Server: 支付成功
        Server->>DB: applyQueryResult → casPaid 纠正 PAYING→PAID
    end

    loop App 自动轮询(refresh=false，只读本地)
        App->>Server: GET /v1/payments/{no} 每2s,最多45次
        Server-->>App: {status, stale=true表示本地可能滞后}
        Note over App: 看到 PAID 即停止；<br/>stale=true 是「没打渠道」的标志，不是失败
    end
    App-->>用户: 显示「支付成功」
```

### 1.1 支付请求 / 响应参数详解

**（1）下单 `POST /v1/payments` 请求体**（`Dtos.CreatePaymentRequest`）

| 字段 | 类型 | 必填 | 语义 / 示例 |
|---|---|---|---|
| `outTradeNo` | string | 否 | 商户订单号；不传服务端自动生成（`R` 开头），长度 6–32 位字母数字 |
| `channel` | enum | 是 | `ALIPAY` / `WECHAT` |
| `scene` | enum | 是 | `APP`（本文）/ `H5` / `NATIVE` / `JSAPI` / `MINI_PROGRAM` |
| `amount` | long | 是 | **单位分**，`10` = 0.10 元。转元在 `AlipayAdapter.yuan()` 完成 |
| `currency` | string | 否 | 默认 `CNY`，当前仅支持 CNY |
| `subject` | string | 否 | 商品标题；空则用 `outTradeNo`。会过滤 `&=/\` 等非法字符，截断 127 字符 |
| `description` | string | 否 | 商品详情，映射到支付宝 `body` |
| `expireAt` | string | 否 | 订单过期时间（ISO）；生成 `time_expire`（格式 `yyyy-MM-dd HH:mm:ss`） |
| `clientIp` | string | 否 | 客户端 IP，风控用 |
| `openId` | string | 否 | 用户标识，支付宝 APP/H5 不需要 |
| `appId` | string | 否 | 调用方 AppID，用于订单归属校验 |
| `returnUrl` | string | 否 | 同步跳回地址（H5 用） |
| `attach` | string | 否 | 透传数据，UrlEncode 后作为 `passback_params` |

**（2）下单响应**（`ApiResponse<PaymentData>` → `Views.PaymentView`）

| 字段 | 语义 / 示例 |
|---|---|
| `outTradeNo` | 本次订单号，如 `R20261215034153GWFW` |
| `channel` / `scene` | `ALIPAY` / `APP` |
| `status` | `INIT` / `PAYING` / `PAID` / `CLOSED` / `REFUNDING` / `REFUNDED` |
| `amount` / `paidAmount` / `refundedAmount` | 单位分：订单额 / 已收 / 已退 |
| `channelTradeNo` | 支付宝交易号（付款后回填，如 `202612…`） |
| `expireAt` / `createdAt` / `paidAt` | ISO 时间；`paidAt` 未付时为空 |
| `nextAction` | `SDK`（APP 拉起）/ `WAP_FORM` / `QRCODE` / `NONE` |
| `channelParams` | Map；APP 场景含 `orderStr`（给 SDK 的签名订单串） |
| `channelMode` | **`SANDBOX`** / `REAL` / `MOCK`，客户端据此设 `EnvUtils` |

**（3）查询 `GET /v1/payments/{outTradeNo}?refresh=…`**

| 参数 | 语义 |
|---|---|
| `refresh=false` | **只读本地 DB**，不打支付宝。返回 `stale=true` 表示「本地可能滞后」。App 自动轮询走这条 |
| `refresh=true` | 若订单未终态，调 `alipay.trade.query` 后写回本地，返回 `stale=false`。手动查询/控制台「查单同步」走这条 |
| 响应 `QueryPaymentData` | `{stale, queriedAt, payment}`，`payment` 结构同上 |

**（4）支付宝异步回调表单关键字段**（`POST /v1/notify/alipay`，`application/x-www-form-urlencoded`）

| 字段 | 语义 / 本项目用途 |
|---|---|
| `sign` / `sign_type` | RSA2 签名，`AlipaySignature.rsaCheckV1` 用**支付宝公钥**验签 |
| `app_id` | 必须与配置 `ALIPAY_APP_ID` 一致，否则 `APPID_MISMATCH` |
| `trade_status` | `TRADE_SUCCESS` / `TRADE_FINISHED` → 支付成功事件；其它 → 忽略 |
| `out_trade_no` | 商户订单号，定位本地订单 |
| `trade_no` | 支付宝交易号，存 `channelTradeNo` |
| `total_amount` | 订单总额（元），转分后与本地 `amount` 比对 |
| `notify_time` | 通知时间，参与 eventId 去重 |
| `refund_fee` | 累计退款额；**存在即判定为退款类通知** |
| `send_back_fee` | 本笔退款额，退款金额校验优先取它 |
| `out_biz_no` | 退款业务号，退款时映射到 `outRefundNo` |
| `currency` | 支付宝回调不带，代码默认 `CNY` |

> 去重键 `eventId = "ALI-" + sha256(out_trade_no|trade_status|notify_time|out_biz_no)[0:24]`，
> 即「同一订单 + 同一状态 + 同一通知时间 + 同一业务号」只处理一次。

### 1.1.5 密钥如何驱动签名与验签（三把密钥各司其职）

时序图里多次出现「签名」「验签」，这里把**每把密钥在哪个环节、对谁签、谁验谁**讲透。
密钥的生成/上传/配置清单见 `15-alipay-sandbox-preparation.md` 第 2 节，本节只讲**运行时怎么被用**。

**（1）三把密钥的角色对照**（最容易混的是前两把的方向）

| 名称 | 谁持有 | 用途 | 进运行时配置？ |
|---|---|---|---|
| 应用私钥 App Private Key | **我方** | 对发出去的每个请求**签名**（下单/查单/退款/关单） | **是**，`ALIPAY_APP_PRIVATE_KEY[_PATH]` |
| 应用公钥 App Public Key | 由我方私钥导出，**上传给支付宝** | 供**支付宝验证我方签名** | 否，上传后即在平台侧，不进我方代码 |
| 支付宝公钥 Alipay Public Key | **支付宝** | 我方**验证支付宝回调/响应的签名** | **是**，`ALIPAY_PUBLIC_KEY[_PATH]` |

一句话记法：**「我的私钥签出去，他的公钥验回来；他的私钥签回来，我的验用他的公钥」**。
签名永远用**自己这方的私钥**，验签永远用**对方那方的公钥**。私钥绝不外泄，公钥可公开。

**（2）两个方向的完整流转**

```
请求方向（我方 → 支付宝）：
  应用私钥(本地) ──SDK签名──> orderStr / API 请求的 sign 字段
      ──> 支付宝用【我方上传的应用公钥】验签 → 通过才受理

回调/响应方向（支付宝 → 我方）：
  支付宝私钥(平台) ──签名──> 异步通知的 sign 字段 / API 响应签名
      ──> 我方用【配置的支付宝公钥】验签 → 通过才处理业务
```

**（3）代码里三处使用点**（对应本文档时序图）

| 使用点 | 代码位置 | 用哪把密钥 | 做什么 |
|---|---|---|---|
| 客户端构造 | `AlipayAdapter` 构造器 `new DefaultAlipayClient(gateway, appId, 私钥, "json", "utf-8", 支付宝公钥, "RSA2")` | **应用私钥** + **支付宝公钥** | 一次注入两把：私钥用于所有请求签名，公钥用于**同步 API 响应验签** |
| 下单签名 | `prepay()` → `client.sdkExecute(request)` | 应用私钥（由上一步客户端持有） | 本地生成 `orderStr`（含 `sign`），**不发网络请求**；钱包拿它拉起收银台 |
| 回调验签 | `parseNotify()` → `AlipaySignature.rsaCheckV1(params, publicKeyText(), "utf-8", "RSA2")` | **支付宝公钥** | 验异步通知签名，失败即 `SIGN_ERROR` 拒绝；验签通过后才进幂等/状态机 |

> 注意 `client.execute()`（查单/退款/关单）这类**同步 API** 的响应验签由 SDK 用构造时注入的
> 支付宝公钥自动完成；而**异步回调**不走 SDK，是我们在 `parseNotify()` 里显式调 `rsaCheckV1` 验签。
> 两条路径都要验签，但一个自动、一个手动。

**（4）配置值怎么被读成密钥文本**（`choose` + `Crypto.readKeyText`）

- `choose(inline, path)`：内联值（纯 Base64）非空则用它，否则用文件路径。两类字段都支持「内联」与「路径」两种写法：
  `ALIPAY_APP_PRIVATE_KEY` / `ALIPAY_APP_PRIVATE_KEY_PATH`、`ALIPAY_PUBLIC_KEY` / `ALIPAY_PUBLIC_KEY_PATH`。
- `Crypto.read(pemOrPath)`：含 `BEGIN` 字样 → 当作 PEM 内容原样返回；否则若路径指向存在的文件 → 读文件；
  都不是 → 当作纯 Base64 内容本身。
- `Crypto.readKeyText()`：去掉 `-----BEGIN/END ...-----` 头尾，再去掉所有空白字符，统一归一化为**纯 Base64 单行**。
  这正是「PEM 文件」和「复制来的 Base64 字符串」能混用的原因。

> 沙箱特别提醒：沙箱的 APPID、应用私钥、支付宝公钥是**一整套配套**的，和生产不能混。
> `ALIPAY_SANDBOX=true` 会把网关切到 `openapi-sandbox.dl.alipaydev.com`；若密钥却是生产的，
> 会报 `isv.invalid-app-id` / `isv.invalid-signature`。改网关开关时，务必确认三件套同属一个环境。

**（5）常见报错与密钥的对应**

| 报错 | 密钥层面的根因 |
|---|---|
| `isv.invalid-signature`（下单） | 应用私钥与上传的应用公钥**不是一对**（曾发生过替换私钥后忘换公钥） |
| 回调 `CHANNEL_SIGN_ERROR` | 配置的支付宝公钥填错，或误把**应用公钥**填进了 `ALIPAY_PUBLIC_KEY`（这里要的是支付宝给的公钥） |
| `isv.invalid-app-id` | 沙箱/生产环境串了：网关、APPID、密钥三者不属于同一环境 |
| 回调验签一直失败但下单正常 | 下单用私钥（没问题），验签用公钥（填错）——两个方向用的是不同密钥，别混为一谈 |

### 1.2 异步与并行机制详解（重点）

**为什么是异步？** 下单 API 返回 `orderStr` 只代表「订单串已生成」，不代表用户已付款。
用户在钱包里付款是**分钟级**的人类操作，服务端不可能同步等待；支付宝因此用**异步通知（webhook）**
在付款完成后主动回调。这是业界支付系统的标准模式：同步链路只负责「创建交易」，
异步链路负责「确认结果」。

**为什么是「一主一备两条通道」而不是三路并驾齐驱？** 这是业界支付的通用模式（webhook 主通知 +
主动查单补偿，Stripe/支付宝官方均推荐）：没有任何单一渠道 100% 可靠，所以要留一条 pull 兜底。
但两条通道**有明确主次**，不是平级竞争：

| 通道 / 触发源 | 触发方 | 可靠性 | 延迟 | 定位 |
|---|---|---|---|---|
| 通道一 · 异步回调 | 支付宝推送 | 沙箱下经常不到公网 | 秒级（到则最快） | **主路径** |
| 通道二 · 触发源B1 手动查单 | 用户/控制台点 | 可靠（主动问） | 取决于人 | 兜底（人工） |
| 通道二 · 触发源B2 定时补偿 | 服务端定时 | 最可靠 | ≤15s + 订单需满 120s | 兜底（自动） |

关键点：**B1 与 B2 不是两条独立路径**，它们共用 `sync()` → `applyQueryResult()` 这**一个**写入方法，
区别只在触发方式（人点 / 定时）。所以准确说法是「两条通道、三个触发源」，而非「三条写入路径」。
时序图里的 `par` 块表达「回调与查单在时间上可能重叠、互不等待」，**不表达「三路赛跑抢先写入」**——
语义上回调优先，查单只在回调缺失/超时时纠偏。

**并发下如何保证不乱？三层防线：**

1. **回调幂等（eventId + 去重表）**：`NotifyService.claim()` 用 `通道 + eventId` 唯一键领取处理权；
   已 `PROCESSED/IGNORED/DEAD` 直接应答成功但不重复处理；处理中未超 30s 也跳过；
   失败最多重试 5 次后置 `DEAD` 告警。**语义是「处理成功过」而非「见过」**——失败的允许重投。
2. **状态机 CAS（收敛点）**：这是两条通道的**唯一汇合处**。`applyPaymentNotify` 与 `applyQueryResult`
   最终都调用 `casPaid(outTradeNo, {INIT,PAYING}, PAID, …)`（JPQL 条件更新，数据库行锁级原子）。
   **两条通道即便同时到达，也只有一个拿到 `updated>0`**，其余返回 0 行直接忽略、不发事件。
3. **终态短路**：`query()` 中 `refresh && !status.isTerminal()`；`applyQueryResult` 与 `applyPaymentNotify`
   遇到已是 `PAID/REFUNDING/REFUNDED` 的订单直接 `return false`。后到者主动放弃，而非覆盖先到者。

> 值得注意的边界：回调去重键 `eventId` 含 `notify_time`。支付宝重投同一笔通知时若 `notify_time`
> 略有变化，幂等表可能识别成新事件而重复处理——但**第 2 层 CAS + 第 3 层终态短路仍会兜住**，
> 不会重复置 PAID、不会重复发事件。这是「幂等表是第一道闸、CAS 是最后一道闸」的意义所在。

**为什么 App 不直接「上报成功」？** `resultStatus=9000` 只是钱包 SDK 的本地回执，
可被伪造、也可能「钱包显示成功但回调/查单失败」。所以代码里 9000 只 `startPolling()`，
真正的 PAID 必须来自服务端两条写入通道之一（回调，或查单纠偏），并经 `casPaid` 落库。
这就是「SDK 回执只作提示，结果以服务端查询为准」。

**一次典型沙箱支付的时间线**（回调未到、靠补偿收敛，即之前遇到的「支付中」现象）：

```
T+0s    App 下单，DB=PAYING
T+8s    用户在沙箱钱包付款成功，支付宝侧 TRADE_SUCCESS
T+8s    SDK 回 9000，App 开始每 2s 轮询（refresh=false，只读本地，仍见 PAYING/stale=true）
T+8s~   异步回调未到公网 —— 本地一直 PAYING（用户看到「支付中」）
T+120s  订单满 paying-timeout-seconds=120，进入补偿扫描范围
T+≤15s  补偿任务打到 alipay.trade.query，CAS 置 PAID，App 轮询读到 PAID → 显示成功
```
> 回调正常到达时，T+8s 就是 PAID，用户几乎无感。补偿是「最后的安全网」，不是主路径。

---

## 2. 退款时序图（控制台发起 + 回调/查单确认）

```mermaid
sequenceDiagram
    autonumber
    actor 用户
    participant Console as Vue3 控制台
    participant Server as Rilapay Server
    participant DB as H2 DB
    participant ALI as 支付宝服务器(沙箱网关)

    用户->>Console: 订单详情点「发起退款」填金额/原因
    Console->>Server: POST /api/console/refunds<br/>(X-Console-Token, outRefundNo, outTradeNo,<br/>refundAmount, totalAmount, reason)
    Server->>Server: 校验:币种CNY/单笔≤实收/累计不超/幂等<br/>(totalAmount须等于本地实收)
    Server->>DB: CAS 预占 reserveRefundAmount(防并发超退)
    Server->>DB: INSERT 退款单 status=APPLIED
    Server->>ALI: alipay.trade.refund<br/>(out_trade_no,out_request_no,<br/>refund_amount,refund_reason)
    ALI-->>Server: fund_change=Y/N + trade_no

    alt 同步成功 fund_change=Y
        Server->>DB: finish APPLIED→SUCCESS, 写 channelRefundNo
        Server->>DB: recalculateOrder(重算已退/订单状态)
        Server->>DB: 写 refund.succeeded 事件
    else 同步处理中/失败
        Server->>DB: casStatus APPLIED→PROCESSING 或 FAIL
    end
    Server-->>Console: RefundView{SUCCESS/PROCESSING/FAIL}
    Console-->>用户: 显示退款结果

    Note over Server: 通道一(退款回调)=主; 通道二(退款查单)=兜底<br/>两通道收敛于退款单 finish(), 后到者见 SUCCESS 即短路
    par 通道一：退款异步回调（主）
        ALI->>Server: POST /v1/notify/alipay<br/>(refund_fee/send_back_fee/out_biz_no/<br/>out_trade_no/trade_status, 回调签名)
        Server->>Server: 验签 → claim幂等 → 判为退款事件
        Note over Server: SUCCESS幂等短路前置<br/>send_back_fee本笔优先, refund_fee累计兼容<br/>累计额需==已退+本笔才放行
        Server->>DB: finish→SUCCESS, recalculateOrder
        Server->>DB: 写 refund.succeeded 事件
        Server-->>ALI: 200 "success"
    and 通道二·触发源B1：退款补偿查单（定时,超时PROCESSING,每15s）
        Server->>DB: scan 超时仍 PROCESSING 的退款单(>120s)
        Server->>Server: RefundCompensationJob → compensate()
        Server->>ALI: alipay.trade.fastpay.refund.query<br/>(out_trade_no,out_request_no)
        ALI-->>Server: refund_status=REFUND_SUCCESS
        Server->>DB: applyRefundQuery 纠正为 SUCCESS
    and 通道二·触发源B2：控制台手动刷新/重试（与B1同一方法）
        Console->>Server: POST /api/console/refunds/{no}/query?refresh=true
        Server->>ALI: alipay.trade.fastpay.refund.query
        ALI-->>Server: 退款状态
        Server->>DB: applyRefundQuery 纠正并回传
    end

    用户->>Console: 「资金明细」查看
    Console->>Server: GET /api/console/ledger
    Server-->>Console: 收款/退款逐笔流水
    Console-->>用户: 展示净入账 = 实收 − 已退
```

### 2.1 退款请求 / 响应参数详解

**（1）发起退款 `POST /api/console/refunds` 请求体**（`Dtos.CreateRefundRequest`）

| 字段 | 类型 | 语义 / 约束 |
|---|---|---|
| `outRefundNo` | string | 退款单号，幂等键；同号同金额重复请求直接返回既有退款单 |
| `outTradeNo` | string | 原支付订单号，必须存在且已支付 |
| `refundAmount` | long | **单位分**，≤ 单笔实收，且累计退款不得超实收 |
| `totalAmount` | long | 订单总额；传入则必须等于本地实收，否则 `AMOUNT_MISMATCH` |
| `reason` | string | 退款原因，映射支付宝 `refund_reason` |
| `attach` | string | 透传数据 |

请求头：`X-Console-Token: <CONSOLE_ADMIN_TOKEN>`（鉴权，缺失/错误 401）。

**（2）退款响应**（`Views.RefundView`）

| 字段 | 语义 |
|---|---|
| `outRefundNo` / `outTradeNo` | 退款单号 / 原订单号 |
| `channel` | `ALIPAY` |
| `status` | `APPLIED` / `PROCESSING` / `SUCCESS` / `FAIL` / `CLOSED` |
| `refundAmount` / `totalAmount` | 本笔退款额 / 订单总额（分） |
| `refundedAmount` | 该订单累计已退（分） |
| `channelRefundNo` | 支付宝退款号（`trade_no`） |
| `createdAt` / `refundedAt` | 创建 / 退款成功时间 |
| `failCode` | 失败码（FAIL 时有值） |

**（3）支付宝退款 API 参数**（`AlipayAdapter.refund`）

| 参数 | 来源 | 说明 |
|---|---|---|
| `out_trade_no` | 本地订单 `outTradeNo` | 原交易号 |
| `out_request_no` | 本地 `outRefundNo` | **退款请求号，幂等键**；同号重复退款支付宝只处理一次 |
| `refund_amount` | `refundAmount` 转元 | 本笔退款金额 |
| `refund_reason` | `reason` | 退款原因 |

**（4）退款回调字段**：与支付共用 `/v1/notify/alipay`，靠 `refund_fee` 非空判定为退款。
关键金额口径：`send_back_fee`=**本笔实际退款额**（优先），`refund_fee`=**该交易累计退款额**（兜底）。

### 2.2 退款的异步与并行机制详解

**同步结果 ≠ 最终结果**：`alipay.trade.refund` 的 `fund_change=Y` 表示「资金已发生变动」（通常即成功），
但支付宝仍会再推一次异步通知。两条路径都写同一个退款单，靠幂等收敛。

**为什么 `send_back_fee` 优先是本 P0 修复点**：多笔部分退款时，第 2 笔的 `refund_fee`
是**累计值**（如前两笔 0.05+0.05，第二笔回调 `refund_fee=0.10`），
若拿它当本笔金额与退款单的 0.05 比对，会判 `AMOUNT_MISMATCH` 并重试到 `DEAD`。
修复规则：`send_back_fee` 优先；缺失时若 `refund_fee == 已退总额 + 本笔` 则视为「重复回调携带累计值」放行。

**为什么 SUCCESS 幂等短路要前置**：已完成退款单的重复回调携带累计金额，
若先做金额校验就会误判；所以代码在 `applyRefundNotify` 开头就 `if (status==SUCCESS) return`。

**退款同样是两条通道**：通道一 = 异步回调（主）；通道二 = 主动查单（兜底），其两个触发源分别是
定时补偿（`RefundCompensationJob`，>120s 的 PROCESSING，每 15s）与控制台手动刷新/重试。
与支付对称：B1/B2 共用 `applyRefundQuery()` 一个写入方法；两通道收敛于退款单 `finish()` 的条件更新，
`SUCCESS` 幂等短路前置，保证只生效一次。

---

## 3. 状态机速查

**支付订单**：`INIT/PAYING` →（回调 或 查单纠偏，统一经 `casPaid` CAS）→ `PAID` →（退款）→ `REFUNDING` → `REFUNDED`
异常分支：`PAYING` → 超时关单 → `CLOSED`；关单后收到成功回调 → 告警 `PAID_AFTER_CLOSED`（需人工退款）。

**退款单**：`APPLIED` →（同步结果 或 回调/查单纠偏，统一经退款 `finish()`）→ `SUCCESS` 或 `FAIL`；处理中停留 `PROCESSING`。

---

## 4. 排障对照表

| 现象 | 对应时序节点 | 最可能原因 |
|---|---|---|
| 支付成功后仍显示「支付中」 | 通道一回调没到，等通道二定时补偿 | 沙箱回调不到公网；订单未满 120s 未进补偿范围 |
| `resultStatus=9000` 但订单未 PAID | SDK 回执≠服务端结果 | 两条写入通道均未落地，看服务端状态 |
| 轮询显示 `stale=true` | App `refresh=false` | 正常：客户端只读本地、未打渠道；不代表失败 |
| 下单返回 50002 | 熔断打开 | 已修：网关 504 不计熔断；若仍现看真实 channelCode |
| 退款回调 `AMOUNT_MISMATCH` | 退款路径 A 金额校验 | 多笔累计口径（已修）；核对 `send_back_fee` |
| 支付宝页「访问已超时」 | 拉起收银台 | 正式版支付宝付沙箱单；换沙箱钱包+买家账号 |
| `isv.invalid-signature` | 下单签名 / 回调验签 | 应用私钥与应用公钥不匹配；或公钥填错 |

> 完整联调步骤见 `13-alipay-sandbox-before-prod.md`；准备工作见 `15-alipay-sandbox-preparation.md`。
