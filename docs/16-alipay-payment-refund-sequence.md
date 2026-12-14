# 支付宝沙箱支付 / 退款 · 时序图与角色行为说明

> 目标：用时序图把「谁在什么时刻、向谁发了什么请求、各自做了什么」讲清楚，作为沙箱联调的学习与排障依据。
> 环境：支付宝沙箱（`ALIPAY_SANDBOX=true`），APP 支付场景，资金虚拟。
> 关联文档：`15-alipay-sandbox-preparation.md`（准备工作）、`13-alipay-sandbox-before-prod.md`（沙箱坑）。

---

## 0. 参与角色（Swim Lane）

| 角色 | 简称 | 职责 |
|---|---|---|
| 用户 / 买家 | 用户 | 在手机上确认付款、输入支付密码；在控制台点退款 |
| Android 客户端 | App | 查能力、下单、调支付宝 SDK 拉起收银台、轮询结果 |
| Vue3 运营控制台 | Console | 展示订单/退款/资金，发起退款与查单 |
| Rilapay 服务端 | Server | 建单、签名下单、验签回调、状态机 CAS、退款、事件、对账 |
| 支付宝开放平台网关 | 支付宝服务器 | 受理下单/查单/退款 API，推送异步通知 |
| 支付宝客户端沙箱版 | 沙箱钱包 | 展示收银台、用户付款、返回 `resultStatus` 给 App |
| H2 数据库 | DB | 存订单/退款单/事件，状态与金额的唯一事实来源 |

---

## 1. 支付时序图（含回调 + 补偿兜底）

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

    App->>Server: POST /v1/payments {channel,scene=APP,amount=10}
    Server->>Server: 校验参数/风控扫描/生成 outTradeNo
    Server->>DB: 插入订单 status=PAYING
    Server->>ALI: alipay.trade.app.pay<br/>(应用私钥签名, trade/app/notify_url)
    ALI-->>Server: orderStr(已签名订单串)
    Server-->>App: {outTradeNo, nextAction=SDK, orderStr, mode=SANDBOX}

    App->>Wallet: PayTask.payV2(orderStr) 拉起收银台
    Wallet-->>用户: 显示 0.10 元收银台
    用户->>Wallet: 输入支付密码确认
    Wallet->>ALI: 沙箱余额扣款(虚拟资金)
    ALI-->>Wallet: 扣款成功
    Wallet-->>App: resultStatus=9000(仅提示,不作准)

    par 路径A：异步回调（主路径）
        ALI->>Server: POST /v1/notify/alipay<br/>(RSA2签名, trade_status=TRADE_SUCCESS)
        Server->>Server: 验签(支付宝公钥)→app_id/金额/币种校验
        Server->>DB: CAS PAYING→PAID, 保存 channelTradeNo/paidAt
        Server->>DB: 写 payment.succeeded 事件
        Server-->>ALI: 200 "success"(确认,不再重推)
    and 路径B：客户端轮询（回调未到时）
        App->>Server: GET /v1/payments/{no}?refresh=true
        Server->>ALI: alipay.trade.query(out_trade_no)
        ALI-->>Server: trade_status=TRADE_SUCCESS + total_amount
        Server->>DB: applyQueryResult 纠正为 PAID
        Server-->>App: status=PAID
    and 路径C：补偿查单（兜底，每15s）
        Server->>DB: 扫描超时仍 PAYING 的订单
        Server->>ALI: alipay.trade.query
        ALI-->>Server: 支付成功
        Server->>DB: 补偿纠正 PAYING→PAID
    end

    App->>Server: GET /v1/payments/{no}
    Server-->>App: status=PAID
    App-->>用户: 显示「支付成功」
```

**关键行为解读**

1. **下单签名在服务端**：`alipay.trade.app.pay` 由服务端用**应用私钥**签名后生成 `orderStr` 返回，App 不接触私钥。
2. **`resultStatus=9000` 不作数**：SDK 回执只是"用户操作完成"的提示，真实结果以服务端为准（03 §P2）。
3. **三条路径都指向同一个状态机**：回调（A）是主路径；客户端轮询（B）和补偿查单（C，每 15s）是回调丢失时的兜底——这正是「沙箱回调经常不到、补偿慢一拍导致短暂显示支付中」的根因。
4. **幂等与校验**：CAS 保证并发只置一次 PAID；金额/币种不符会写 `PAYMENT_ABNORMAL` 告警并拒绝；关单后收到成功回调会告警需人工退款。
5. **网关瞬时错误**：沙箱网关偶发 504/HTML 错误页，已标记为不可熔断，不会误触发 50002。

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
    Console->>Server: POST /api/console/refunds<br/>(X-Console-Token, outTradeNo, amount)
    Server->>Server: 校验:币种CNY/金额≤实收/累计不超/幂等
    Server->>DB: CAS 预占退款额度 reserveRefundAmount
    Server->>DB: 插入退款单 status=APPLIED
    Server->>ALI: alipay.trade.refund<br/>(out_trade_no, out_request_no, refund_amount)
    ALI-->>Server: 退款结果(fund_change)

    alt 同步成功 fund_change=Y
        Server->>DB: finish APPLIED→SUCCESS
        Server->>DB: recalculateOrder(重算已退金额/订单状态)
        Server->>DB: 写 refund.succeeded 事件
    else 同步处理中/失败
        Server->>DB: casStatus APPLIED→PROCESSING 或 FAIL
    end
    Server-->>Console: 退款单状态(SUCCESS/PROCESSING)
    Console-->>用户: 显示退款结果

    par 路径A：退款异步回调（主路径）
        ALI->>Server: POST /v1/notify/alipay<br/>(refund_fee/send_back_fee, 回调签名)
        Server->>Server: 验签→本笔金额校验<br/>(send_back_fee优先, refund_fee累计兼容)
        Note over Server: SUCCESS幂等短路前置<br/>避免累计金额误判AMOUNT_MISMATCH
        Server->>DB: finish→SUCCESS, recalculateOrder
        Server->>DB: 写 refund.succeeded 事件
        Server-->>ALI: 200 "success"
    and 路径B：退款补偿查单（兜底，超时PROCESSING）
        Server->>DB: 扫描超时仍 PROCESSING 的退款单
        Server->>ALI: alipay.trade.fastpay.refund.query
        ALI-->>Server: refund_status=REFUND_SUCCESS
        Server->>DB: applyRefundQuery 纠正为 SUCCESS
    end

    用户->>Console: 「资金明细」查看
    Console->>Server: GET /api/console/ledger
    Server-->>Console: 收款/退款逐笔流水
    Console-->>用户: 展示净入账 = 实收 − 已退
```

**关键行为解读**

1. **防超退是两层**：先汇总校验给出可读错误，真正防并发超退靠 `reserveRefundAmount` 的 CAS 预占。
2. **部分退款不改变「已支付」**：退一笔后订单仍 PAID，累计退满才变 REFUNDED；控制台「资金明细」按实收−已退算净入账。
3. **退款金额口径是本笔优先**：`send_back_fee`（本笔）优先，`refund_fee`（累计）兜底；多笔部分退款时若误用累计值会被判 `AMOUNT_MISMATCH`（P0 已修，7 项单测锁定）。
4. **回调幂等短路前置**：SUCCESS 状态直接忽略重复回调，避免累计金额触发金额校验误判。
5. **退款回调也是支付宝推的**：同样经 `/v1/notify/alipay`，用支付宝公钥验签；补偿查单是回调丢失时的兜底。

---

## 3. 状态机速查

**支付订单**：`INIT/PAYING` →（回调/查单/补偿 CAS）→ `PAID` →（退款）→ `REFUNDING` → `REFUNDED`
异常分支：`PAYING` → 超时关单 → `CLOSED`；关单后收到成功回调 → 告警 `PAID_AFTER_CLOSED`（需人工退款）。

**退款单**：`APPLIED` →（同步结果/回调/补偿）→ `SUCCESS` 或 `FAIL`；处理中停留 `PROCESSING`。

---

## 4. 排障对照表

| 现象 | 对应时序节点 | 最可能原因 |
|---|---|---|
| 支付成功后仍显示「支付中」 | 路径 A 回调没到，等路径 C 补偿 | 沙箱回调不到公网；补偿间隔内尚未扫到 |
| `resultStatus=9000` 但订单未 PAID | SDK 回执≠服务端结果 | 回调/查单未落地，看服务端状态 |
| 下单返回 50002 | 熔断打开 | 已修：网关 504 不计熔断；若仍现看真实 channelCode |
| 退款回调 `AMOUNT_MISMATCH` | 退款路径 A 金额校验 | 多笔累计口径（已修）；核对 send_back_fee |
| 支付宝页「访问已超时」 | 拉起收银台 | 正式版支付宝付沙箱单；换沙箱钱包+买家账号 |
| `isv.invalid-signature` | 下单签名 / 回调验签 | 应用私钥与应用公钥不匹配；或公钥填错 |

> 完整联调步骤见 `13-alipay-sandbox-before-prod.md`；准备工作见 `15-alipay-sandbox-preparation.md`。
