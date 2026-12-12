# Rilapay 统一支付接口文档（字段级）v0.1

## 0. 文档信息

| 项 | 内容 |
| --- | --- |
| 文档编号 | 02（接续 `01-payment-requirements-v0.1.md`） |
| 版本 | v0.1（字段级规范初稿，待评审） |
| 状态 | Draft，不作为开发依据，评审通过后转 v1.0 冻结 |
| 编写日期 | 2026-12-12 |
| 上游依据 | `01` 文档 **§2.5 统一接口契约**（接口清单、响应包络、状态枚举、错误码）、§2.6 签名验签、§2.7 回调、§1.5 状态机、§2.9 对账 |
| 覆盖范围 | P1~P14 全部对外接口的字段级定义、事件机制、完整请求响应示例、待确认字段口径 |
| 不覆盖 | 渠道适配层内部实现细节（属 01 §2.5.8 SPI）、UI 交互、运营后台页面、财务系统对接字段 |
| 变更记录 | v0.1 首版：按 01 §2.5 细化到字段级；新增事件机制章节；新增 4 处可选字段（见第 6 章差异清单） |

### 0.1 阅读前提

- 本文只定义**对外唯一 API**。微信与支付宝的一切差异（签名算法、金额单位、参数命名、回调格式）都在适配层内部消化，调用方**不需要也不允许**感知。
- 与 `01` 的关系：`01` 定契约骨架（有哪些接口、什么状态、什么错误码），本文定字段细节（每个字段的类型、长度、必填、示例）。**冲突时以 01 的枚举与错误码为准**，字段细节以本文为准，差异统一登记在第 6 章。
- 文档中示例订单号 `R20261212000123`、金额 `19900`（= 199.00 元）全文复用，便于横向对比。

### 0.2 章节对应

| 本文 | 01 文档对应 | 说明 |
| --- | --- | --- |
| 第 1 章 通用约定 | §2.5.3 / §2.5.4 / §2.5.6 | 头、包络、错误码、枚举 |
| 第 2 章 接口详情 | §2.5.2 接口清单 + §2.5.7 健壮性表 | 逐接口字段化 |
| 第 3 章 事件机制 | §2.5.2 P8/P9 + §2.7 回调设计 | 平台回调 → 标准化事件 |
| 第 4 章 完整示例 | §2.5.3 / §2.5.4 | 微信 / 支付宝对照 |
| 第 5 章 待确认 | §5 待确认问题清单 | 字段口径类问题 |

---

## 1. 通用约定

### 1.1 基础信息

| 项 | 约定 |
| --- | --- |
| Base URL | `https://{host}/v1`（生产与测试使用不同 host，禁止混用密钥） |
| 传输 | HTTPS（TLS 1.2+），请求与响应均 `application/json; charset=utf-8` |
| 方法语义 | 查询用 `GET`，创建/变更用 `POST`；不使用 `PUT/PATCH/DELETE` |
| 时间格式 | ISO8601 带时区，如 `2026-12-12T12:15:00+08:00`；服务端统一存 UTC，响应回显 +08:00 |
| 金额 | `int64`，单位**分**，币种固定 `CNY`；不接受小数、字符串、负数 |
| 枚举 | 全大写下划线，如 `WECHAT`、`MINI_PROGRAM`；新增值客户端须有默认分支 |
| 字段命名 | `camelCase`；未知字段必须忽略，不得报错 |
| 空值 | 不返回 `null` 字段（缺省即无值）；`0` 与空字符串含义不同，需按字段说明判断 |
| 字符集 | UTF-8，`subject` 支持中文 |

### 1.2 公共请求头

| 头 | 必填 | 类型/长度 | 示例 | 说明 |
| --- | --- | --- | --- | --- |
| `X-Request-Id` | 是 | UUID(36) | `2f8c9a1e-...` | 客户端生成，幂等与日志关联主键 |
| `X-Trace-Id` | 否 | string(64) | `9a1b7c...` | 缺省由服务端生成并回传 |
| `X-Timestamp` | 是 | 秒级时间戳 | `1797022919` | 与服务端偏差 ≤ 300s，超出返回 `40001` |
| `X-Nonce` | 是 | string(32) | `a1b2c3d4` | 300s 内不可重复，重复视为重放 |
| `X-Signature` | 是 | base64(344) | `MEUCIQ...` | 签名串见 1.7 |
| `Idempotency-Key` | 写接口必填 | string(64) | `2f8c9a1e-...` | 缺省取 `X-Request-Id`；同键 24h 内返回首次结果 |
| `X-App-Id` | 否 | string(32) | `wxa1b2c3` | 多 AppID 场景标识调用来源（P1 可用 body.appId 替代，见第 5 章 F1） |

### 1.3 统一响应包络

所有接口（含错误）都返回同一结构：

| 字段 | 类型 | 必有 | 说明 |
| --- | --- | --- | --- |
| `success` | bool | 是 | 等价于 `code == "0"`，仅为方便调用方 |
| `code` | string(5) | 是 | 统一错误码，见 1.8；`"0"` 表示成功 |
| `message` | string(64) | 是 | 可展示文案（中文），**不作为逻辑判断依据** |
| `requestId` | string(36) | 是 | 回显请求的 `X-Request-Id` |
| `traceId` | string(64) | 是 | 全链路 ID |
| `channel` | enum | 否 | `WECHAT` / `ALIPAY`；与渠道无关的接口（P12/P13/P14）不返回 |
| `data` | object | 否 | 业务数据；失败时为 `null` 或缺省 |

补充约定：

- `message` 可能随文案优化而变，**任何逻辑判断只能依赖 `code`**。
- 失败时 `data` 允许携带诊断字段：`channelCode`（渠道原始码，如微信 `NOT_ENOUGH`、支付宝 `ACQ.TRADE_NOT_EXIST`）、`channelMessage`（渠道原始描述）。
- `data` 中不返回内部 ID（主键、数据库自增号），只返回业务号。

### 1.4 分页规范

| 参数 | 类型 | 必填 | 默认 | 约束 |
| --- | --- | --- | --- | --- |
| `pageNo` | int | 否 | 1 | ≥1 |
| `pageSize` | int | 否 | 20 | 1~100 |

分页响应 `data` 固定结构：`list`（数组）、`pageNo`、`pageSize`、`total`、`hasNext`（bool）。

### 1.5 金额与单位

| 场景 | 对外字段 | 单位 | 示例 |
| --- | --- | --- | --- |
| 应付/实收/已退 | `amount` / `paidAmount` / `refundedAmount` / `refundAmount` / `totalAmount` | 分 | `19900` |
| 对账金额（本地） | `localAmount` | 分 | `19900` |
| 对账金额（渠道） | `channelAmount` | 分 | `19900` |

规则：

1. 适配层负责与渠道单位互转（微信分、支付宝元字符串），**转换只在适配层发生**，网关与业务侧永远是分。
2. 元 → 分必须用十进制定点（`BigDecimal`），禁止 `double`/`float`。
3. 金额校验必须使用 `equals` 语义比较整数，不允许容差。

### 1.6 HTTP 状态码

| HTTP | 语义 | 典型 code |
| --- | --- | --- |
| 200 | 网关已处理，业务结果看 `code` | `0`、`20001`、`30003` 等 |
| 400 | 请求格式/签名错误 | `10001`、`40001` |
| 401/403 | 鉴权失败、无权访问 | `40001` |
| 429 | 限流 | `40003`（带 `Retry-After`） |
| 500/503 | 网关内部错误 / 降级中 | `50001`、`50002` |

### 1.7 请求签名（防重放）

```
signContent = HTTP_METHOD + "\n"
            + PATH_WITH_QUERY + "\n"
            + X-Timestamp + "\n"
            + X-Nonce + "\n"
            + SHA256(body).hex   // GET 请求 body 为空串的 SHA256
signature   = base64(RSA-SHA256(signContent, clientPrivateKey))
```

- 服务端用调用方公钥验签；调用方私钥/公钥由网关侧签发与轮换（对应 01 §2.10）。
- 校验顺序：`X-Timestamp` 窗口 → `X-Nonce` 去重 → 验签 → 参数校验 → 幂等 → 业务。
- 任一失败：`40001`，不进入业务逻辑。

### 1.8 统一错误码

沿用 01 §2.5.6，**不新增、不改语义**。为便于按接口查阅，此处按「是否可重试」重排：

| 可重试 | code |
| --- | --- |
| 否（调用方修正） | `10001` `10002` `10003` `10004` `20001` `20002` `20003` `20004` `20005` `20006` `20007` `30002` `30004` `30005` `40001` `40002` |
| 是（退避/先查单） | `30001`(视渠道码) `30003` `40003` `50001` `50002` `50003` `60001` `60002` |

完整含义见 01 §2.5.6 表格；本文各接口只列「该接口可能出现的错误码子集」。

### 1.9 枚举字典

| 枚举 | 取值 | 用途 |
| --- | --- | --- |
| `channel` | `WECHAT` `ALIPAY` | 支付渠道 |
| `scene` | `APP` `H5` `JSAPI` `MINI_PROGRAM` `NATIVE` | 支付场景 |
| `status`（支付） | `INIT` `PAYING` `PAID` `CLOSED` `REFUNDING` `REFUNDED` | 与 01 §1.5 / §2.5.5 完全一致 |
| `status`（退款） | `APPLIED` `PROCESSING` `SUCCESS` `FAIL` `CLOSED` | 退款单状态 |
| `nextAction` | `NONE` `SDK` `REDIRECT` `QRCODE` `WAP_FORM` | 前端渲染策略 |
| `payMethod` | `BALANCE` `DEBIT_CARD` `CREDIT_CARD` `HUABEI` `UNKNOWN` | 仅报表，可为空 |
| `taskStatus` | `RUNNING` `SUCCESS` `FAIL` `PARTIAL` | 对账任务状态 |
| `diffType` | `LOCAL_ONLY` `CHANNEL_ONLY` `AMOUNT_MISMATCH` `REFUND_MISMATCH` `STATUS_MISMATCH` | 对账差异分类（对应 01 §2.9 五类差异） |
| `handleStatus` | `PENDING` `AUTO_FIXED` `MANUAL_FIXED` `IGNORED` | 差异处理状态 |
| `eventType` | 见第 3 章 | 事件类型 |

---

## 2. 接口详情（P1~P14）

### 2.0 接口总览

| 编号 | 方法与路径 | 幂等键 | 客户端超时 | 限流 | 触发事件 |
| --- | --- | --- | --- | --- | --- |
| P1 | `POST /v1/payments` | `outTradeNo` / `Idempotency-Key` | 3s | 单用户 5 QPS、单 IP 30 QPS | 无（同步返回）；后续由 P8/P9 产生 |
| P2 | `GET /v1/payments/{outTradeNo}` | 天然 | 2s | 单订单 2 QPS | 无 |
| P3 | `POST /v1/payments/{outTradeNo}/close` | `outTradeNo` | 3s | 单订单 1 QPS | `payment.closed` |
| P4 | `POST /v1/payments/{outTradeNo}/sync` | 天然 | 3s | 单订单 1 QPS | 状态变化时产生对应事件 |
| P5 | `POST /v1/refunds` | `outRefundNo` | 5s | 单订单 1 QPS、商户 20 QPS | `refund.succeeded` / `refund.failed` |
| P6 | `GET /v1/refunds/{outRefundNo}` | 天然 | 2s | 单退款单 2 QPS | 无 |
| P7 | `POST /v1/refunds/{outRefundNo}/retry` | `outRefundNo` | 5s | 同 P5 | 同 P5 |
| P8 | `POST /v1/notify/wechat` | 平台事件 ID | 平台侧 5s | 独立配额 | `payment.succeeded` 等 |
| P9 | `POST /v1/notify/alipay` | 订单号+状态+时间哈希 | 平台侧 5s | 独立配额 | `payment.succeeded` 等 |
| P10 | `POST /v1/recons` | `billDate+channel+billType` | 10s | 并发 1 | `recon.completed` |
| P11 | `GET /v1/recons/{taskId}` | 天然 | 2s | 10 QPS | 无 |
| P12 | `GET /v1/recons/diffs` | 天然 | 5s | 10 QPS | 无 |
| P13 | `GET /v1/statements/{billDate}` | 天然 | 2s | 5 QPS | 无 |
| P14 | `GET /v1/capabilities` | 天然 | 1s | 单端 1 QPS | 无（能力变更走 `capability.changed`，见 3.2） |

### 2.1 P1 创建支付（下单）

| 项 | 内容 |
| --- | --- |
| 接口名 | 创建支付 / 统一下单 |
| 方法与路径 | `POST /v1/payments` |
| 用途 | 为业务订单创建一笔支付单，返回前端拉起支付所需参数 |
| 幂等 | 同一 `outTradeNo` 24h 内重复调用返回**首次结果**，不会重复创建渠道订单 |
| 超时 | 客户端 3s；网关到渠道 connect 2s / read 5s；**网关不自动重试**（结果未知时先 P2/P4 查单） |
| 限流 | 单用户 5 QPS、单 IP 30 QPS，超限 `40003` |
| 触发事件 | 同步不产生事件；渠道首笔支付成功后由 P8/P9 产生 `payment.succeeded` |

**请求参数（body）**

| 字段 | 类型 | 必填 | 约束 | 示例 | 说明 |
| --- | --- | --- | --- | --- | --- |
| `outTradeNo` | string | 是 | 6~32，`[A-Za-z0-9]`，全局唯一 | `R20261212000123` | 业务订单号，由业务侧生成；重复提交即幂等 |
| `channel` | enum | 是 | `WECHAT` `ALIPAY` | `WECHAT` | 支付渠道 |
| `scene` | enum | 是 | `APP` `H5` `JSAPI` `MINI_PROGRAM` `NATIVE` | `APP` | 支付场景，决定返回的 `nextAction` |
| `amount` | int64 | 是 | 1 ~ 渠道单笔上限 | `19900` | 单位分；由服务端按订单计算，禁止直接信任前端 |
| `currency` | string | 是 | 固定 `CNY` | `CNY` | 目前仅人民币 |
| `subject` | string | 是 | 1~127，无 `<>'"&` | `订单 R20261212000123` | 渠道收银台展示；不同行业由业务侧传入 |
| `description` | string | 否 | ≤255 | `购买 1 件商品` | 附加描述 |
| `expireAt` | string | 否 | ISO8601，未来 5min~2h | `2026-12-12T12:15:00+08:00` | 缺省 15 分钟；到期由系统关单 |
| `clientIp` | string | 条件 | IPv4/IPv6 | `203.0.113.10` | `scene=H5` 必填（微信 H5 下单必需） |
| `openId` | string | 条件 | ≤64 | `oUpF8uMuAJO_M2pxb1Q9zNjWeS6o` | `scene=JSAPI/MINI_PROGRAM` 必填 |
| `appId` | string | 条件 | ≤32 | `wxa1b2c3d4` | 多 AppID 时必填（详见第 5 章 F1） |
| `returnUrl` | string | 否 | ≤512，须在白名单内 | `https://m.example.com/pay/result` | 仅前端回跳提示，**不作为支付依据** |
| `attach` | string | 否 | ≤127 | `{"bizId":"123"}` | 原样透传，回调/事件中原样返回 |
| `channelExt` | object | 否 | 见 2.1.3 | — | 渠道专属参数，业务方不应使用 |

**场景必填矩阵**

| scene | `clientIp` | `openId` | `appId` | 说明 |
| --- | --- | --- | --- | --- |
| `APP` | — | — | 建议 | 微信 APP 支付需开放平台移动应用 AppID |
| `H5` | 必填 | — | 建议 | 微信 H5 需 `payer_client_ip` 与 `h5_info.type` |
| `JSAPI` | — | 必填 | 必填（服务号） | 公众号内网页 |
| `MINI_PROGRAM` | — | 必填 | 必填（小程序） | 小程序内支付 |
| `NATIVE` | — | — | 建议 | PC 扫码，需已备案网站 |

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `payment` | object | 支付单对象，字段见下 |

`payment` 对象：

| 字段 | 类型 | 示例 | 说明 |
| --- | --- | --- | --- |
| `outTradeNo` | string | `R20261212000123` | 业务订单号 |
| `channel` | enum | `WECHAT` | 渠道 |
| `scene` | enum | `APP` | 场景 |
| `status` | enum | `PAYING` | 支付状态（01 §2.5.5） |
| `amount` | int64 | `19900` | 应付金额（分） |
| `paidAmount` | int64 | `0` | 实收金额（分），未支付为 0 |
| `refundedAmount` | int64 | `0` | 累计已退（分） |
| `channelTradeNo` | string | 空 | 渠道交易号，未支付缺省 |
| `expireAt` | string | `2026-12-12T12:15:00+08:00` | 支付过期时间 |
| `createdAt` | string | `2026-12-12T12:00:00+08:00` | 创建时间 |
| `paidAt` | string | 空 | 支付时间，未支付缺省 |
| `nextAction` | enum | `SDK` | 前端渲染策略 |
| `channelParams` | object | 见下 | 前端 SDK 参数，业务方不得解析 |

`channelParams` 随渠道与场景变化（结构由适配层保证，字段名固定）：

| channel + scene | `nextAction` | `channelParams` 字段 |
| --- | --- | --- |
| `WECHAT` + `APP` | `SDK` | `appId` `partnerId` `prepayId` `package` `nonceStr` `timeStamp` `sign` |
| `WECHAT` + `JSAPI`/`MINI_PROGRAM` | `SDK` | `appId` `timeStamp` `nonceStr` `package` `signType` `paySign` |
| `WECHAT` + `H5` | `REDIRECT` | `h5Url` |
| `WECHAT` + `NATIVE` | `QRCODE` | `codeUrl` |
| `ALIPAY` + `APP` | `SDK` | `orderStr` |
| `ALIPAY` + `H5` | `WAP_FORM` | `formHtml` `redirectUrl`（二选一） |
| `ALIPAY` + `MINI_PROGRAM`/`JSAPI` | `SDK` | `tradeNo` |
| `ALIPAY` + `NATIVE` | `QRCODE` | `qrCode` |

**示例响应（微信 APP）**

```json
{
  "success": true,
  "code": "0",
  "message": "OK",
  "requestId": "2f8c9a1e-1c2b-4d3e-9f00-7a1b2c3d4e5f",
  "traceId": "9a1b7c2d3e4f5a6b",
  "channel": "WECHAT",
  "data": {
    "payment": {
      "outTradeNo": "R20261212000123",
      "channel": "WECHAT",
      "scene": "APP",
      "status": "PAYING",
      "amount": 19900,
      "paidAmount": 0,
      "refundedAmount": 0,
      "expireAt": "2026-12-12T12:15:00+08:00",
      "createdAt": "2026-12-12T12:00:05+08:00",
      "nextAction": "SDK",
      "channelParams": {
        "appId": "wxa1b2c3d4e5f6g7h8",
        "partnerId": "1900000109",
        "prepayId": "wx12120005987654321abcdef",
        "package": "Sign=WXPay",
        "nonceStr": "5K8264ILTKCH16CQ2502SI8ZNMTM67VS",
        "timeStamp": "1797022805",
        "sign": "C380BEC2BFD727A4B6845133519F3AD6"
      }
    }
  }
}
```

**可能的错误码**

| code | 场景 |
| --- | --- |
| `10001` | 缺参、字段格式错、`scene` 非法 |
| `10002` | `amount` ≤0 或超渠道上限 |
| `10003` | `outTradeNo` 格式非法 |
| `10004` | 场景与端不匹配（如微信内调 H5） |
| `20002` | 订单处于不允许下单的状态（如已 REFUNDED） |
| `20004` | 该订单已支付（重复支付拦截） |
| `20007` | 订单已过期 |
| `30001` | 渠道明确拒绝（如商户号未开通该产品时被封装的通用失败） |
| `30002` | 渠道签名/证书错误 |
| `30003` | 渠道超时，结果未知（**必须先 P2 查询**，不得直接重发） |
| `30004` | 渠道未开通该产品/场景（`capability` 未覆盖） |
| `30005` | `openId` 缺失或不属于该 AppID |
| `40002` | 渠道风控拦截 |
| `40003` | 限流 |
| `50001` `50002` `50003` | 系统错误 / 依赖不可用 / 同键并发处理中 |

**备注**

- `status` 首次下单固定为 `PAYING`（已实际调起渠道下单）；若渠道调用失败则为错误响应，不落 `PAYING`。
- 重复调用（同 `outTradeNo`）时，若首次已成功且未过 `expireAt`，返回同一 `channelParams`，不再向渠道下单。
- `amount` 必须由服务端按订单计算：本文档要求的「不信任前端」指前端只能传 `outTradeNo`，`amount` 应来自订单表。
- 微信 H5 场景若在微信内置浏览器发起，直接返回 `10004`，前端应改用 JSAPI。

### 2.2 P2 查询支付

| 项 | 内容 |
| --- | --- |
| 接口名 | 查询支付结果 |
| 方法与路径 | `GET /v1/payments/{outTradeNo}` |
| 用途 | 获取支付单权威状态；前端轮询、回调补偿、客服排查都用它 |
| 幂等 | 天然幂等 |
| 超时 | 客户端 2s；渠道 read 3s；网络类失败可重试 2 次（退避 200ms / 500ms） |
| 限流 | 单订单 2 QPS（前端轮询建议 2s 一次，扫码场景 2~3s 一次） |
| 触发事件 | 无 |

**请求参数**

| 位置 | 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- | --- |
| path | `outTradeNo` | string | 是 | 6~32 | 业务订单号 |
| query | `refresh` | bool | 否 | 默认 `false` | `true` 时强制向渠道查询并刷新本地状态；`false` 优先返回本地状态 |

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `payment` | object | 同 2.1 的 `payment` 结构，一次性返回 `channelTradeNo`、`paidAt`、`paidAmount`、`refundedAmount` |
| `stale` | bool | `true` 表示本次结果来自本地库（渠道不可用/未开启 `refresh`），调用方应稍后重试或容忍延迟 |
| `queriedAt` | string | 本次查询时间 |

**示例响应**

```json
{
  "success": true,
  "code": "0",
  "message": "OK",
  "requestId": "3a7d2b10-...",
  "traceId": "b1c2d3e4",
  "channel": "WECHAT",
  "data": {
    "stale": false,
    "queriedAt": "2026-12-12T12:01:10+08:00",
    "payment": {
      "outTradeNo": "R20261212000123",
      "channel": "WECHAT",
      "scene": "APP",
      "status": "PAID",
      "amount": 19900,
      "paidAmount": 19900,
      "refundedAmount": 0,
      "channelTradeNo": "4200001234202612123456789012",
      "expireAt": "2026-12-12T12:15:00+08:00",
      "createdAt": "2026-12-12T12:00:05+08:00",
      "paidAt": "2026-12-12T12:00:52+08:00",
      "nextAction": "NONE",
      "channelParams": {}
    }
  }
}
```

**可能的错误码**：`10001`（订单号格式）、`20001`（订单不存在）、`30002`、`30003`、`40003`、`50002`、`50003`。

**备注**

- `refresh=true` 时若渠道超时，仍返回本地状态且 `stale=true`，同时透出 `channelCode`；**不要**把 `stale=true` 当成失败。
- 查询不做状态回退：本地 `PAID` 不会因渠道返回 `NOTPAY` 而降级（异常情况走告警与人工核查，对应 01 §1.5 特殊场景）。

### 2.3 P3 关单/撤销

| 项 | 内容 |
| --- | --- |
| 接口名 | 关闭支付单 |
| 方法与路径 | `POST /v1/payments/{outTradeNo}/close` |
| 用途 | 用户取消、超时、库存不足时主动关单，释放库存与权益 |
| 幂等 | 同一 `outTradeNo` 重复调用返回成功（已关闭视为成功） |
| 超时 | 客户端 3s；渠道 read 5s；可重试 2 次 |
| 限流 | 单订单 1 QPS |
| 触发事件 | `payment.closed`（仅当状态实际由非终态变为 `CLOSED`） |

**请求参数**

| 位置 | 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- | --- |
| path | `outTradeNo` | string | 是 | 6~32 | 业务订单号 |
| body | `reason` | string | 否 | ≤64 | 关单原因，如 `USER_CANCEL` `TIMEOUT` `STOCK_SHORTAGE` |

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `payment` | object | 关单后的支付单（`status=CLOSED`） |
| `closed` | bool | 是否本次实际关闭（`false` 表示此前已是终态，幂等返回） |

**示例响应**

```json
{ "success": true, "code": "0", "message": "OK", "requestId": "...", "traceId": "...", "channel": "WECHAT",
  "data": { "closed": true, "payment": { "outTradeNo": "R20261212000123", "status": "CLOSED", "amount": 19900, "paidAmount": 0, "refundedAmount": 0 } } }
```

**可能的错误码**：`10001`、`20001`、`20002`（已支付/已退款，不允许关单）、`20003`（已关闭，幂等场景一般返回成功）、`30003`、`40003`、`50002`。

**备注**

- **必须调渠道关单接口**，不能只改本地状态，否则会出现「本地已关、渠道仍可支付」（01 §1.5）。
- 渠道侧暂不可达时返回 `30003`，本地标记 `PENDING_CLOSE`，由补偿任务重试；此时业务侧不得立即释放库存。

### 2.4 P4 强制同步（运维/补偿）

| 项 | 内容 |
| --- | --- |
| 接口名 | 与渠道强制对账式同步 |
| 方法与路径 | `POST /v1/payments/{outTradeNo}/sync` |
| 用途 | 补偿任务与运维使用：忽略本地状态，直接以渠道结果覆盖可变更字段 |
| 幂等 | 天然幂等 |
| 超时 | 客户端 3s；渠道 read 5s |
| 限流 | 单订单 1 QPS |
| 触发事件 | 若状态发生变化，产生对应事件（如 `payment.succeeded`） |

**请求参数**：仅 path `outTradeNo`（6~32）。

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `payment` | object | 同步后的支付单 |
| `changed` | bool | 本次是否发生状态变化 |
| `previousStatus` | enum | 变化前状态 |
| `syncSource` | string | 固定 `CHANNEL_QUERY` |

**可能的错误码**：`10001`、`20001`、`30003`、`40003`、`50002`。

**备注**：本接口供内部与运维调用，不对前端开放；业务侧查询请用 P2。

### 2.5 P5 申请退款

| 项 | 内容 |
| --- | --- |
| 接口名 | 发起退款（全额 / 部分） |
| 方法与路径 | `POST /v1/refunds` |
| 用途 | 对已支付订单退款，支持多次部分退款 |
| 幂等 | **`outRefundNo` 唯一**；重复提交返回首次结果，绝不产生第二笔退款 |
| 超时 | 客户端 5s；渠道 connect 2s / read 10s；**禁止换号重试**（重试走 P7） |
| 限流 | 单订单 1 QPS、单商户 20 QPS |
| 触发事件 | `refund.succeeded` / `refund.failed`（由退款回调或查单确定） |

**请求参数（body）**

| 字段 | 类型 | 必填 | 约束 | 示例 | 说明 |
| --- | --- | --- | --- | --- | --- |
| `outRefundNo` | string | 是 | 6~32，`[A-Za-z0-9]`，全局唯一 | `RF20261212000001` | 退款单号；重试必须复用 |
| `outTradeNo` | string | 是 | 6~32 | `R20261212000123` | 原支付单号 |
| `refundAmount` | int64 | 是 | 1 ~（`paidAmount - refundedAmount`） | `5000` | 本次退款金额（分） |
| `totalAmount` | int64 | 否 | 等于 `paidAmount` | `19900` | 原订单实收金额（分），用于二次校验；不一致返回 `20005` |
| `reason` | string | 否 | ≤80 | `用户申请退款` | 退款原因，会透传渠道 |
| `attach` | string | 否 | ≤127 | `{"ticket":"T1"}` | 透传字段 |
| `channelExt` | object | 否 | — | — | 渠道专属（如支付宝退款 `refund_reason` 细分），业务方不应使用 |

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `refund` | object | 退款单对象，见下 |

`refund` 对象：

| 字段 | 类型 | 示例 | 说明 |
| --- | --- | --- | --- |
| `outRefundNo` | string | `RF20261212000001` | 退款单号 |
| `outTradeNo` | string | `R20261212000123` | 原支付单号 |
| `channel` | enum | `WECHAT` | 渠道 |
| `status` | enum | `PROCESSING` | `APPLIED` `PROCESSING` `SUCCESS` `FAIL` `CLOSED` |
| `refundAmount` | int64 | `5000` | 本次退款（分） |
| `totalAmount` | int64 | `19900` | 原实收（分） |
| `refundedAmount` | int64 | `5000` | 该支付单**累计**已退（分） |
| `channelRefundNo` | string | 空 | 渠道退款单号，成功后返回 |
| `createdAt` | string | `2026-12-12T12:05:00+08:00` | 创建时间 |
| `refundedAt` | string | 空 | 退款成功时间 |
| `failCode` | string | 空 | 失败时的统一错误码 |

**示例响应**

```json
{
  "success": true, "code": "0", "message": "OK", "requestId": "...", "traceId": "...", "channel": "WECHAT",
  "data": {
    "refund": {
      "outRefundNo": "RF20261212000001",
      "outTradeNo": "R20261212000123",
      "channel": "WECHAT",
      "status": "PROCESSING",
      "refundAmount": 5000,
      "totalAmount": 19900,
      "refundedAmount": 5000,
      "createdAt": "2026-12-12T12:05:00+08:00"
    }
  }
}
```

**可能的错误码**

| code | 场景 |
| --- | --- |
| `10001` `10002` | 参数非法 / 金额非法 |
| `20001` | 支付单不存在 |
| `20002` | 订单状态不允许退款（未支付、已关闭） |
| `20005` | `totalAmount` 与实收不一致 |
| `20006` | 累计退款超过实收 |
| `30001` | 渠道明确拒绝（如可退余额不足） |
| `30002` `30003` `30004` | 签名/证书错误、超时、退款产品未开通 |
| `40002` `40003` | 风控拦截、限流 |
| `50003` | 同号退款正在处理中（**用 P6 查询，不要重复提交**） |

**备注**

- 部分退款可多次调用，`refundedAmount` 为累计值；全额退完后支付单 `status=REFUNDED`，部分退款期间仍为 `PAID`（01 §2.5.5）。
- 渠道侧「受理成功」≠「退款到账」，最终以 `refund.succeeded` 事件或 P6 查询为准。
- 退款资金来自商户待结算余额：余额不足时渠道返回失败，映射为 `30001`（01 §1.8）。

### 2.6 P6 查询退款

| 项 | 内容 |
| --- | --- |
| 接口名 | 查询退款 |
| 方法与路径 | `GET /v1/refunds/{outRefundNo}` |
| 用途 | 退款结果确认、补偿、客服查询 |
| 幂等 | 天然幂等 |
| 超时 | 客户端 2s；渠道 read 5s；可重试 2 次 |
| 限流 | 单退款单 2 QPS |
| 触发事件 | 无 |

**请求参数**：path `outRefundNo`（6~32）；query `refresh`（bool，默认 `false`）。

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `refund` | object | 同 2.5 的 `refund` 结构 |
| `stale` | bool | 结果是否来自本地缓存 |

**可能的错误码**：`10001`、`20001`、`30002`、`30003`、`40003`、`50002`。

### 2.7 P7 退款重试（同号重发）

| 项 | 内容 |
| --- | --- |
| 接口名 | 退款重试 |
| 方法与路径 | `POST /v1/refunds/{outRefundNo}/retry` |
| 用途 | 退款处于 `FAIL` 或长时间 `PROCESSING` 时，**用同一退款单号**重新发起 |
| 幂等 | `outRefundNo` 唯一；成功后再次调用返回成功而非再退一次 |
| 超时 | 客户端 5s；渠道 read 10s |
| 限流 | 同 P5；同一退款单最多 3 次/天 |
| 触发事件 | `refund.succeeded` / `refund.failed` |

**请求参数**

| 位置 | 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- | --- |
| path | `outRefundNo` | string | 是 | 6~32 | 退款单号 |
| body | `operator` | string | 否 | ≤32 | 操作人标识，记入审计日志 |
| body | `remark` | string | 否 | ≤128 | 备注 |

**响应 `data`**：`refund`（同 2.5）+ `attemptCount`（int，累计尝试次数）。

**可能的错误码**：`10001`、`20001`、`20002`（已成功无需重试）、`20006`、`30001`、`30003`、`40003`、`50003`。

**备注**

- 服务端必须校验「传入的 `outRefundNo` 与请求体/历史记录一致」，禁止在此接口内换号。
- 每日 3 次上限用于防止与渠道状态不同步导致的无限重试；超限转人工。

### 2.8 P8 微信支付回调入口（内部）

| 项 | 内容 |
| --- | --- |
| 接口名 | 微信回调接收 |
| 方法与路径 | `POST /v1/notify/wechat` |
| 用途 | 接收微信支付异步通知（支付结果、退款结果），验签 → 解密 → 标准化 → 落事件 |
| 调用方 | **仅微信支付平台**，不对业务方开放；路径已在商户平台配置 |
| 幂等 | 平台事件 `id` 唯一索引（对应 01 §2.7） |
| 超时 | 网关须在 **300ms** 内应答（业务处理异步化） |
| 限流 | 独立配额，按来源 IP + 渠道限速 |
| 触发事件 | 解密后按 `event_type` 映射为 `payment.succeeded` / `refund.succeeded` / `refund.failed` 等 |

**处理链路**：接收 → 记录原始报文（含头） → 用平台证书/公钥验 `Wechatpay-Signature` → 用 APIv3 密钥 AES-256-GCM 解密 `resource` → 幂等（`channel + event_id`）→ 校验订单存在、金额一致、`mchid`/`appid` 匹配 → 状态机 CAS → 应答 → 异步投递事件。

**请求头（平台提供，需校验）**

| 头 | 用途 |
| --- | --- |
| `Wechatpay-Signature` | 签名值，需用平台证书/公钥验签 |
| `Wechatpay-Timestamp` | 签名时间戳，偏差 > 5 分钟视为无效 |
| `Wechatpay-Nonce` | 签名随机串 |
| `Wechatpay-Serial` | 平台证书序列号或 `PUB_KEY_ID_xxx` 公钥 ID |
| `Wechatpay-Signature-Type` | 签名类型（如 `WECHATPAY2-SHA256-RSA2048`） |

**请求体（平台格式，网关只解析必要字段）**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 事件 ID，用作幂等键 |
| `event_type` | string | 如 `TRANSACTION.SUCCESS`、`REFUND.SUCCESS`、`REFUND.ABNORMAL`、`REFUND.CLOSED` |
| `resource_type` | string | `encrypt-resource` |
| `resource.algorithm` | string | `AEAD_AES_256_GCM` |
| `resource.ciphertext` | string | 密文（解密后为交易/退款对象） |
| `resource.associated_data` / `resource.nonce` | string | 解密参数 |
| `summary` | string | 摘要，仅用于展示 |

**应答约定**

| 情况 | HTTP | 应答体 | 平台行为 |
| --- | --- | --- | --- |
| 处理成功 / 幂等重复 | 200 | `{"code":"SUCCESS","message":"成功"}` | 停止重试 |
| 验签失败 / 参数异常 | 400 | `{"code":"FAIL","message":"签名校验失败"}` | 按策略重试 |
| 内部处理异常 | 500 | `{"code":"FAIL","message":"系统异常"}` | 按策略重试 |

**备注**

- 验签失败**必须拒绝并告警**，不得「先处理后验签」。
- 平台重试窗口有限（约 24 小时），超窗只能靠 P2/P4 主动查单兜底（01 §2.7）。
- 原始报文（含头、body）必须落库或对象存储，用于争议回溯；保留期按合规要求。

### 2.9 P9 支付宝回调入口（内部）

| 项 | 内容 |
| --- | --- |
| 接口名 | 支付宝异步通知接收 |
| 方法与路径 | `POST /v1/notify/alipay` |
| 用途 | 接收支付宝 `notify_url` 通知（`trade_status`、退款通知） |
| 调用方 | **仅支付宝开放平台** |
| 幂等 | `outTradeNo + tradeStatus + notifyTime` 哈希（支付宝无统一事件 ID） |
| 超时 | 300ms 内应答 |
| 限流 | 独立配额，按来源 IP 限速 |
| 触发事件 | `payment.succeeded` / `refund.succeeded` / `refund.failed` |

**处理链路**：接收（`application/x-www-form-urlencoded`） → 参数字典序去 `sign`/`sign_type` 验签（支付宝公钥） → 校验 `app_id`、`seller_id`、`out_trade_no`、`total_amount`、`trade_status` → 幂等 → 状态机 CAS → 应答 `success` → 异步投递事件。

**关键字段（平台格式）**

| 字段 | 说明 |
| --- | --- |
| `notify_id` | 通知 ID（可辅助去重） |
| `notify_time` | 通知时间，参与幂等键 |
| `app_id` / `seller_id` | 必须与本地配置一致，否则拒绝 |
| `out_trade_no` | 商户订单号 |
| `trade_no` | 支付宝交易号 |
| `trade_status` | 仅 `TRADE_SUCCESS` / `TRADE_FINISHED` 视为成功 |
| `total_amount` | **元**字符串（如 `199.00`），适配层转分后与本地比对 |
| `refund_fee` | 退款通知中的退款金额（元） |
| `out_biz_no` | 退款请求号，对应 `outRefundNo` |
| `gmt_payment` / `gmt_refund` | 支付/退款时间 |

**应答约定**

| 情况 | HTTP | 应答体 | 平台行为 |
| --- | --- | --- | --- |
| 处理成功 / 重复通知 | 200 | 纯文本 `success` | 停止重试 |
| 验签失败、参数不一致 | 200 | 纯文本 `fail` 或不含 `success` 的任意内容 | 按策略重试（最多约 8 次） |
| 内部异常 | 200 | 纯文本 `fail` | 按策略重试 |

**备注**

- 支付宝对「应答内容不含 `success`」即视为失败，因此**必须返回纯文本 `success`**，不能返回 JSON。
- `total_amount` 必须做元→分转换后再比对，绝不能用字符串直接比较（`"199.0"` vs `"199.00"`）。
- `TRADE_CLOSED` 仅在 `refund` 场景下表示全额退款完成，映射需谨慎（01 §2.6）。

### 2.10 P10 发起对账任务

| 项 | 内容 |
| --- | --- |
| 接口名 | 创建对账任务 |
| 方法与路径 | `POST /v1/recons` |
| 用途 | 按「账期 + 渠道 + 账单类型」下载账单并与本地流水比对 |
| 幂等 | `billDate + channel + billType` 唯一；重复提交返回既有任务（`reused=true`） |
| 超时 | 客户端 10s（接口仅创建任务，实际执行异步）；渠道下载 60s |
| 限流 | 同渠道同账期并发 1，防重复下载 |
| 触发事件 | `recon.completed`（成功/失败/部分成功均触发） |

**请求参数（body）**

| 字段 | 类型 | 必填 | 约束 | 示例 | 说明 |
| --- | --- | --- | --- | --- | --- |
| `billDate` | string | 是 | `yyyy-MM-dd`，不得晚于昨日 | `2026-12-11` | 账期（交易日） |
| `channel` | enum | 是 | `WECHAT` `ALIPAY` | `WECHAT` | 渠道 |
| `billType` | enum | 否 | `TRADE` `FUND`，默认 `TRADE` | `TRADE` | 交易账单 / 资金账单 |
| `force` | bool | 否 | 默认 `false` | `false` | `true` 时忽略已存在的成功任务重跑 |

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `taskId` | string | 任务 ID，用于 P11 查询 |
| `billDate` / `channel` / `billType` | — | 回显 |
| `status` | enum | `RUNNING` `SUCCESS` `FAIL` `PARTIAL` |
| `reused` | bool | 是否复用已有任务 |
| `createdAt` | string | 创建时间 |

**可能的错误码**：`10001`（日期/枚举非法）、`20001`（同参数任务冲突且未允许重跑）、`60001`（账单尚未生成）、`60002`（任务执行失败）、`40003`、`50002`。

**备注**：账单通常为 T-1 生成，交易日当天调用大概率返回 `60001`，建议固定在每日 09:00 后执行。

### 2.11 P11 查询对账任务

| 项 | 内容 |
| --- | --- |
| 接口名 | 对账任务详情 |
| 方法与路径 | `GET /v1/recons/{taskId}` |
| 用途 | 查看任务进度与汇总结果 |
| 幂等 | 天然 |
| 超时 | 客户端 2s |
| 限流 | 10 QPS |
| 触发事件 | 无 |

**请求参数**：path `taskId`（≤32）。

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `taskId` | string | 任务 ID |
| `billDate` / `channel` / `billType` | — | 回显 |
| `status` | enum | `RUNNING` `SUCCESS` `FAIL` `PARTIAL` |
| `channelCount` | int | 渠道账单笔数 |
| `localCount` | int | 本地流水笔数 |
| `matchedCount` | int | 匹配笔数 |
| `diffCount` | int | 差异笔数 |
| `channelAmount` | int64 | 渠道合计金额（分） |
| `localAmount` | int64 | 本地合计金额（分） |
| `startedAt` / `finishedAt` | string | 起止时间 |
| `errorCode` | string | 失败时的统一错误码 |

**可能的错误码**：`10001`、`20001`（任务不存在）、`60002`（任务异常终止）、`40003`。

### 2.12 P12 查询对账差异

| 项 | 内容 |
| --- | --- |
| 接口名 | 对账差异明细 |
| 方法与路径 | `GET /v1/recons/diffs` |
| 用途 | 逐笔查看差异，支撑差错处理闭环（01 §2.9） |
| 幂等 | 天然 |
| 超时 | 客户端 5s |
| 限流 | 10 QPS |
| 触发事件 | 无 |

**请求参数（query）**

| 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- |
| `billDate` | string | 是 | `yyyy-MM-dd` | 账期 |
| `channel` | enum | 否 | `WECHAT` `ALIPAY` | 缺省查全部 |
| `diffType` | enum | 否 | 见 1.9 | 差异类型筛选 |
| `handleStatus` | enum | 否 | `PENDING` `AUTO_FIXED` `MANUAL_FIXED` `IGNORED` | 处理状态筛选 |
| `pageNo` / `pageSize` | int | 否 | 默认 1 / 20 | 分页 |

**响应 `data`**：分页结构，`list` 元素字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `diffId` | string | 差异 ID |
| `billDate` / `channel` | — | 账期与渠道 |
| `diffType` | enum | `LOCAL_ONLY`（本地有渠道无）`CHANNEL_ONLY`（渠道有本地无）`AMOUNT_MISMATCH` `REFUND_MISMATCH` `STATUS_MISMATCH` |
| `outTradeNo` | string | 业务订单号（缺失时为空并标记 `CHANNEL_ONLY`） |
| `channelTradeNo` | string | 渠道交易号 |
| `localAmount` / `channelAmount` | int64 | 本地/渠道金额（分） |
| `localStatus` / `channelStatus` | string | 本地统一状态 / 渠道原始状态 |
| `handleStatus` | enum | 处理状态 |
| `handleRemark` | string | 处理说明（人工填写） |
| `createdAt` / `handledAt` | string | 创建/处理时间 |

**可能的错误码**：`10001`、`60001`（该账期无账单）、`40003`。

### 2.13 P13 账单文件

| 项 | 内容 |
| --- | --- |
| 接口名 | 获取账单文件信息与下载地址 |
| 方法与路径 | `GET /v1/statements/{billDate}` |
| 用途 | 财务下载原始账单，用于二次核对与归档 |
| 幂等 | 天然 |
| 超时 | 客户端 2s |
| 限流 | 5 QPS |
| 触发事件 | 无 |

**请求参数**：path `billDate`（`yyyy-MM-dd`）；query `channel`（必填：`WECHAT`/`ALIPAY`）、`billType`（可选，默认 `TRADE`）。

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `billDate` / `channel` / `billType` | — | 回显 |
| `fileUrl` | string | 预签名下载 URL（对象存储），有效期见 `urlExpireAt` |
| `urlExpireAt` | string | URL 过期时间 |
| `checksum` | string | 文件 SHA256（落库时计算） |
| `recordCount` | int | 记录数（含汇总行剔除后的明细数） |
| `totalAmount` | int64 | 交易合计（分） |
| `refundAmount` | int64 | 退款合计（分） |

**可能的错误码**：`10001`、`60001`（账单文件不存在）、`40003`。

**备注**：原始文件必须长期保存并记录校验和；`fileUrl` 为短期签名地址，不得对外长期暴露。

### 2.14 P14 渠道能力查询

| 项 | 内容 |
| --- | --- |
| 接口名 | 渠道与场景能力 |
| 方法与路径 | `GET /v1/capabilities` |
| 用途 | 收银台按端渲染可用支付方式，避免死按钮（01 §1.3 / §2.5.8 `capability()`） |
| 幂等 | 天然 |
| 超时 | 客户端 1s |
| 限流 | 单端 1 QPS |
| 触发事件 | 能力变化时由运维触发 `capability.changed`（见 3.2） |

**请求参数**：query `channel`（可选，缺省返回全部）、`scene`（可选，缺省返回全部场景）。

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `channels` | array | 渠道列表 |
| `channels[].channel` | enum | `WECHAT` / `ALIPAY` |
| `channels[].available` | bool | 渠道级是否可用（受开关与资质疑影响） |
| `channels[].scenes` | array | 场景能力列表 |
| `scenes[].scene` | enum | `APP` `H5` `JSAPI` `MINI_PROGRAM` `NATIVE` |
| `scenes[].available` | bool | 该渠道该场景是否可用 |
| `scenes[].productName` | string | 渠道产品名（如 `JSAPI支付`、`手机网站支付`） |
| `scenes[].limits.minAmount` / `maxAmount` | int64 | 单笔限额（分） |
| `scenes[].requiredFields` | array | 该场景必填字段，如 `["openId","appId"]` |
| `scenes[].reasonCode` | string | 不可用原因（统一错误码，如 `30004`） |
| `scenes[].reasonMessage` | string | 不可用原因描述 |
| `scenes[].supportsPartialRefund` | bool | 是否支持部分退款 |
| `updatedAt` | string | 能力配置最后更新时间 |

**可能的错误码**：`40003`、`50002`。

**备注**：前端**必须**以本接口结果为准渲染按钮；渠道故障（L0/L1 降级）时本接口应反映为 `available=false` 并给 `reasonCode`，而不是让用户点了失败。

---

## 3. 事件机制

### 3.1 事件是什么、不是什么

- **是**：网关在「状态机完成一次合法迁移」后，向业务方推送的**标准化变更通知**，用于解耦（发货、开通权益、发券、通知客服）。
- **不是**：支付结果的唯一事实来源。事件可能丢失、重复、延迟、乱序，最终一致性必须依赖 P2 查询（实时）+ P4 同步（分钟级补偿）+ 对账（天级兜底）。**事件只能作为触发器，不能作为唯一依据**（详见 3.8）。

事件的产生路径：

```
微信/支付宝回调(P8/P9) ──┐
查单补偿任务(P2/P4) ─────┼──▶ 状态机 CAS 成功 ──▶ 生成事件 ──▶ 事件表(唯一 eventId)
人工运维操作(P3/P7) ─────┘                                   │
                                                             ├─▶ 推送(HTTP，至少一次)
                                                             └─▶ 落库待业务方拉取(补偿)
```

### 3.2 事件类型清单

| `eventType` | 触发来源 | 触发时机 | 关键载荷 | 幂等键 | 是否终态 |
| --- | --- | --- | --- | --- | --- |
| `payment.succeeded` | P8/P9 回调、P2/P4 查单 | 支付状态变为 `PAID` | `payment` 完整对象 + `payMethod` | 支付单号 + `PAID` | 是（对支付而言） |
| `payment.closed` | P3 关单、超时任务、渠道关闭 | 状态变为 `CLOSED` | `payment` + `closeReason` | 支付单号 + `CLOSED` | 是 |
| `payment.abnormal` | 状态机冲突检测 | 关单后收到支付成功、金额不符等 | `payment` + `abnormalType` + 原始报文引用 | 支付单号 + 异常类型 + 发生时间 | 否（需人工） |
| `refund.succeeded` | P8/P9 退款回调、P6 查单 | 退款单变为 `SUCCESS` | `refund` 完整对象 | 退款单号 + `SUCCESS` | 是 |
| `refund.failed` | P8/P9 退款回调、P6 查单 | 退款单变为 `FAIL` | `refund` + `failCode` | 退款单号 + `FAIL` | 否（可重试） |
| `recon.completed` | P10 任务结束 | 对账任务变为 `SUCCESS`/`FAIL`/`PARTIAL` | `taskId` + 汇总 + `diffCount` | `taskId` | 是 |
| `capability.changed` | 运维开关/资质变更 | 能力表更新 | `channels` 简版 | 版本号 | 否 |

约定：

- 事件类型使用「领域.动作」小写点分命名；`payment.*` / `refund.*` / `recon.*` / `capability.*` 四类前缀固定。
- `payment.abnormal` 是兜底事件（对应 01 §1.5 特殊场景 1），**必须有人工处置流程**，不能静默。
- 事件只描述「已发生的事实」，不携带业务动作指令（如「请发货」），动作由业务方自行决定。

### 3.3 事件报文结构

```json
{
  "eventId": "evt_20261212_9f3a7c21",
  "eventType": "payment.succeeded",
  "eventVersion": "1.0",
  "occurredAt": "2026-12-12T12:00:52+08:00",
  "sequence": 3,
  "channel": "WECHAT",
  "outTradeNo": "R20261212000123",
  "outRefundNo": null,
  "payment": { "...": "同 2.1 payment 结构" },
  "refund": null,
  "extra": {
    "payMethod": "BALANCE",
    "payerOpenIdMasked": "oUpF***eS6o",
    "channelCode": null
  }
}
```

| 字段 | 类型 | 必有 | 说明 |
| --- | --- | --- | --- |
| `eventId` | string(40) | 是 | 全局唯一，消费方**必须**以此去重并记录 |
| `eventType` | enum | 是 | 见 3.2 |
| `eventVersion` | string | 是 | 事件结构版本，当前 `1.0`；新增字段不升版本 |
| `occurredAt` | string | 是 | 事实发生时间（非推送时间） |
| `sequence` | int64 | 是 | 同一 `outTradeNo`（或 `outRefundNo`）内单调递增，用于乱序判断 |
| `channel` | enum | 是 | `WECHAT` / `ALIPAY` |
| `outTradeNo` | string | 是 | 业务订单号 |
| `outRefundNo` | string | 否 | 退款类事件必填 |
| `payment` / `refund` | object | 否 | 完整对象，字段定义分别见 2.1 / 2.5；**不裁剪字段**，便于消费方免二次查询 |
| `extra` | object | 否 | 附加信息；`payerOpenIdMasked` 已脱敏，**不得**用于需要完整 openid 的调用 |

> 事件载荷中**不包含**签名密钥、证件、完整手机号等敏感信息；`extra` 只放已脱敏数据（01 §2.10）。

### 3.4 事件签名与验签

事件推送使用与 API 请求不同的密钥（`eventSecret`），避免共用导致的重放风险。

| 项 | 约定 |
| --- | --- |
| 签名算法 | `HMAC-SHA256`（推荐，配置简单）或 `RSA-SHA256`（多消费方场景） |
| 待签串 | `eventId + "\n" + eventType + "\n" + timestamp + "\n" + rawBody` |
| 请求头 | `X-Event-Id`、`X-Event-Type`、`X-Event-Timestamp`、`X-Event-Nonce`、`X-Event-Signature`、`X-Event-Key-Id` |
| 时间窗 | 时间戳偏差 > 300s 直接拒绝（`401`） |
| 密钥轮换 | 支持双密钥并行（`X-Event-Key-Id` 指定版本），新密钥生效 7 天后停用旧密钥 |
| 失败处理 | 验签失败返回 `401` 并**不重试**（防止被伪造流量放大），同时告警 |

消费方校验顺序：时间窗 → `Nonce` 去重 → 验签 → `eventId` 去重 → 顺序判断 → 业务处理。

### 3.5 推送、重试与补偿

| 项 | 约定 |
| --- | --- |
| 投递语义 | **至少一次**（at-least-once），不保证顺序，不保证不重复 |
| 成功判定 | 消费方返回 2xx 且响应体为 `{"code":"0"}`（或空体）；其余均视为失败 |
| 重试间隔 | 10s、30s、1m、5m、15m、1h、3h、6h（24 小时内 8 次），带随机抖动 |
| 超时 | 单次推送连接 2s、读取 5s；失败即进入下次重试 |
| 死信 | 8 次失败后进入死信队列，触发**告警**（P1 级），并保留人工重放能力 |
| 主动补偿 | 定时任务：①每 5 分钟扫描 24h 内「状态已变更但事件未投递成功」的记录重推；②每日对账后按差异重放对应事件 |
| 拉取兜底 | 提供「按 `outTradeNo` 重放事件」的运维接口（内部），消费方也可直接调 P2 查询 |

### 3.6 去重与乱序

**去重**：消费方必须以 `eventId` 建唯一索引（建议保留 ≥ 30 天）。重复投递时直接返回成功，不重复执行业务（如重复发货、重复加积分）。

**乱序**：同一订单可能先收到 `refund.succeeded` 再收到 `payment.succeeded`（渠道重试导致）。处理规则：

1. 比较 `sequence`：小于已处理最大 `sequence` 的事件**丢弃**并记录（不报错）。
2. `sequence` 更大的事件到达时，若与本地状态冲突（如本地 `CLOSED` 收到 `payment.succeeded`），**不直接改状态**，调用 P2 查询以渠道结果为准，必要时转 `payment.abnormal` 人工处理。
3. 事件载荷中的 `payment.status` 仅作参考，**状态机迁移必须以 P2 查询结果或已校验的回调为输入**。

**并发**：同一订单的事件必须串行消费（按 `outTradeNo` 哈希分区，或消费侧加订单级锁），避免并发更新导致状态回退。

### 3.7 消费方契约与失败告警

| 要求 | 说明 |
| --- | --- |
| 快速应答 | 收到事件后 ≤ 500ms 内应答，耗时逻辑异步入队（与 P8/P9 的 300ms 应答原则一致） |
| 幂等 | 以 `eventId` 去重；业务动作自身也要幂等（发货单唯一、权益发放唯一） |
| 顺序 | 单订单串行，跨订单可并行 |
| 失败重试 | 本地处理失败返回非 2xx，让网关重试；不要返回 200 后再丢弃 |
| 告警 | 消费失败率 > 1% 或死信数 > 0 立即告警；连续 3 次同单失败升级人工 |
| 可观测 | 记录 `eventId`、`outTradeNo`、`sequence`、处理耗时、结果，可按 traceId 串联 |

**告警分级建议**

| 级别 | 触发条件 | 处置 |
| --- | --- | --- |
| P0 | 验签失败率突增、事件推送成功率 < 90% | 立即介入，检查密钥与网络 |
| P1 | 死信队列有新增、`payment.abnormal` 出现 | 当日处理，核对资金 |
| P2 | 单事件重试 > 3 次 | 次日排查 |

### 3.8 事件与主动查询的关系（关键约束）

```
事件到达 ──▶ 校验(验签/去重/顺序) ──▶ 是否与本地状态一致？
                                        │是 ──▶ 执行业务(幂等) ──▶ 记录
                                        │否 ──▶ 调 P2 查询(权威) ──▶ 以查询结果迁移状态
                                                                      │仍冲突 ──▶ payment.abnormal + 人工
事件未到达(超时) ──▶ 定时补偿扫 PAYING/REFUNDING ──▶ P4 sync ──▶ 状态迁移 ──▶ 补发事件
对账(T+1) ──▶ 逐笔比对 ──▶ 差异 ──▶ 补单/退款/人工
```

必须遵守的四条：

1. **事件不作为唯一依据**：任何「仅凭事件就发货/开通」的实现都必须能通过 P2 复核，且复核失败时不产生资损。
2. **不因事件缺失而阻塞用户**：用户支付成功但事件未到，前端应采用「P2 轮询 → 超时提示」而非一直转圈。
3. **补偿必须存在**：定时查单任务是必需品，不是优化项（01 §2.7 第 4 条）。
4. **对账是最后防线**：事件、查单都失效时，T+1 对账必须能发现「渠道有、本地无」的漏单（01 §2.9）。

---

## 4. 完整示例（微信 / 支付宝对照）

场景：App 内购买 199.00 元商品，订单号 `R20261212000123`，用户分别选择微信与支付宝。

### 4.1 微信：下单 → 支付 → 退款

**① P1 请求**

```http
POST /v1/payments
X-Request-Id: 2f8c9a1e-1c2b-4d3e-9f00-7a1b2c3d4e5f
X-Timestamp: 1797022800
X-Nonce: a1b2c3d4
X-Signature: MEUCIQDx...（略）
Idempotency-Key: 2f8c9a1e-1c2b-4d3e-9f00-7a1b2c3d4e5f
Content-Type: application/json

{
  "outTradeNo": "R20261212000123",
  "channel": "WECHAT",
  "scene": "APP",
  "amount": 19900,
  "currency": "CNY",
  "subject": "订单 R20261212000123",
  "description": "购买 1 件商品",
  "expireAt": "2026-12-12T12:15:00+08:00",
  "appId": "wxa1b2c3d4e5f6g7h8",
  "attach": "{\"bizId\":\"123\"}"
}
```

**② P1 响应**（同 2.1 示例，`channelParams` 为微信 APP 二次签名参数）

```json
{
  "success": true, "code": "0", "message": "OK",
  "requestId": "2f8c9a1e-1c2b-4d3e-9f00-7a1b2c3d4e5f",
  "traceId": "9a1b7c2d3e4f5a6b",
  "channel": "WECHAT",
  "data": { "payment": {
    "outTradeNo": "R20261212000123", "channel": "WECHAT", "scene": "APP",
    "status": "PAYING", "amount": 19900, "paidAmount": 0, "refundedAmount": 0,
    "expireAt": "2026-12-12T12:15:00+08:00", "createdAt": "2026-12-12T12:00:05+08:00",
    "nextAction": "SDK",
    "channelParams": {
      "appId": "wxa1b2c3d4e5f6g7h8",
      "partnerId": "1900000109",
      "prepayId": "wx12120005987654321abcdef",
      "package": "Sign=WXPay",
      "nonceStr": "5K8264ILTKCH16CQ2502SI8ZNMTM67VS",
      "timeStamp": "1797022805",
      "sign": "C380BEC2BFD727A4B6845133519F3AD6"
    }
  } }
}
```

**③ 平台回调（P8 收到，摘要）**

```http
POST /v1/notify/wechat
Wechatpay-Signature: 6geH...（略）
Wechatpay-Timestamp: 1797022852
Wechatpay-Nonce: 4c9f1b...
Wechatpay-Serial: PUB_KEY_ID_0119000001092026121200...
Wechatpay-Signature-Type: WECHATPAY2-SHA256-RSA2048

{
  "id": "EV-2026121200001",
  "event_type": "TRANSACTION.SUCCESS",
  "resource_type": "encrypt-resource",
  "resource": {
    "algorithm": "AEAD_AES_256_GCM",
    "ciphertext": "GkR...（AES-256-GCM 密文，解密后含 transaction_id / out_trade_no / amount.total / success_time）",
    "associated_data": "transaction",
    "nonce": "f1e2d3c4"
  },
  "summary": "支付成功"
}
```

**④ P8 应答**

```json
{"code": "SUCCESS", "message": "成功"}
```

**⑤ 标准化事件（推送给业务方）**

```http
POST {业务方回调地址}
X-Event-Id: evt_20261212_9f3a7c21
X-Event-Type: payment.succeeded
X-Event-Timestamp: 1797022852
X-Event-Nonce: 7b3c1a9d
X-Event-Signature: 9c2f...（HMAC-SHA256）
X-Event-Key-Id: k1

{
  "eventId": "evt_20261212_9f3a7c21",
  "eventType": "payment.succeeded",
  "eventVersion": "1.0",
  "occurredAt": "2026-12-12T12:00:52+08:00",
  "sequence": 2,
  "channel": "WECHAT",
  "outTradeNo": "R20261212000123",
  "payment": {
    "outTradeNo": "R20261212000123", "channel": "WECHAT", "scene": "APP",
    "status": "PAID", "amount": 19900, "paidAmount": 19900, "refundedAmount": 0,
    "channelTradeNo": "4200001234202612123456789012",
    "expireAt": "2026-12-12T12:15:00+08:00",
    "createdAt": "2026-12-12T12:00:05+08:00",
    "paidAt": "2026-12-12T12:00:52+08:00",
    "nextAction": "NONE", "channelParams": {}
  },
  "extra": { "payMethod": "BALANCE", "payerOpenIdMasked": "oUpF***eS6o" }
}
```

**⑥ P5 退款请求**

```json
POST /v1/refunds
{
  "outRefundNo": "RF20261212000001",
  "outTradeNo": "R20261212000123",
  "refundAmount": 19900,
  "totalAmount": 19900,
  "reason": "用户申请退款"
}
```

**⑦ P5 响应**

```json
{
  "success": true, "code": "0", "message": "OK", "requestId": "...", "traceId": "...", "channel": "WECHAT",
  "data": { "refund": {
    "outRefundNo": "RF20261212000001", "outTradeNo": "R20261212000123", "channel": "WECHAT",
    "status": "PROCESSING", "refundAmount": 19900, "totalAmount": 19900, "refundedAmount": 19900,
    "createdAt": "2026-12-12T12:10:00+08:00"
  } }
}
```

### 4.2 支付宝：下单 → 支付 → 退款

**① P1 请求**（与微信**只有 `channel` 不同**，其余字段完全一致）

```json
{
  "outTradeNo": "R20261212000123",
  "channel": "ALIPAY",
  "scene": "APP",
  "amount": 19900,
  "currency": "CNY",
  "subject": "订单 R20261212000123",
  "description": "购买 1 件商品",
  "expireAt": "2026-12-12T12:15:00+08:00",
  "appId": "2021004123456789",
  "attach": "{\"bizId\":\"123\"}"
}
```

**② P1 响应**

```json
{
  "success": true, "code": "0", "message": "OK",
  "requestId": "2f8c9a1e-1c2b-4d3e-9f00-7a1b2c3d4e5f",
  "traceId": "9a1b7c2d3e4f5a6b",
  "channel": "ALIPAY",
  "data": { "payment": {
    "outTradeNo": "R20261212000123", "channel": "ALIPAY", "scene": "APP",
    "status": "PAYING", "amount": 19900, "paidAmount": 0, "refundedAmount": 0,
    "expireAt": "2026-12-12T12:15:00+08:00", "createdAt": "2026-12-12T12:00:05+08:00",
    "nextAction": "SDK",
    "channelParams": {
      "orderStr": "alipay_sdk=alipay-sdk-java&app_id=2021004123456789&biz_content=%7B%22out_trade_no%22%3A%22R20261212000123%22%2C%22total_amount%22%3A%22199.00%22...%7D&charset=utf-8&format=json&method=alipay.trade.app.pay&sign=abc123...&sign_type=RSA2&timestamp=2026-12-12+12%3A00%3A05&version=1.0"
    }
  } }
}
```

> 注意：`orderStr` 内部的 `total_amount=199.00` 是**元**字符串，这是适配层内部转换结果；业务方只拿到不透明字符串，不应解析。

**③ 平台异步通知（P9 收到，`application/x-www-form-urlencoded`，摘要）**

```
notify_id=2026121200222120058012345678
notify_time=2026-12-12 12:00:52
app_id=2021004123456789
seller_id=2088123456789012
out_trade_no=R20261212000123
trade_no=2026121222001412345678901234
trade_status=TRADE_SUCCESS
total_amount=199.00
gmt_payment=2026-12-12 12:00:51
sign=abc123...&sign_type=RSA2
```

**④ P9 应答（必须是纯文本）**

```
success
```

**⑤ 标准化事件**：结构同 4.1 ⑤，差异仅 `channel=ALIPAY`、`channelTradeNo` 为支付宝 `trade_no`、`sequence` 独立计数。

**⑥ P5 退款**：请求体与微信**完全相同**（`refundAmount` 仍是 `19900` 分），网关在适配层转换为 `refund_amount=199.00`。

**⑦ P5 响应**：结构与微信一致，仅 `channel=ALIPAY`。

### 4.3 两家差异对照（对外可见部分）

| 可见点 | 微信 | 支付宝 | 是否允许业务方处理 |
| --- | --- | --- | --- |
| `channel` | `WECHAT` | `ALIPAY` | 是（仅用于展示文案/图标） |
| `channelParams` 字段名 | `prepayId` 等 7 个 | `orderStr` | **否**，整体透传给对应 SDK |
| `channelTradeNo` 来源 | `transaction_id` | `trade_no` | 否（仅存储与展示） |
| 金额单位（对外） | 分 | 分 | 统一 |
| 回调应答 | JSON `{"code":"SUCCESS"}` | 纯文本 `success` | 否（网关内部实现） |
| 其余字段（`outTradeNo`/`status`/`amount`/`paidAt`/`nextAction`） | 完全一致 | 完全一致 | 是 |

---

## 5. 问题与待确认（字段口径）

以下字段口径需要业务/技术共同拍板，未确认前按「建议默认」实现。

| 编号 | 问题 | 影响 | 建议默认 | 级别 |
| --- | --- | --- | --- | --- |
| F1 | `appId` 是否必须由调用方传入？还是网关按 `scene` 自动选择默认 AppID？ | 多小程序/多公众号/多应用时，不传会错配渠道 AppID（常见故障） | 一期：可选，缺省取该场景默认 AppID；二期：多 AppID 时强制 | 高 |
| F2 | `totalAmount` 是否强制必填（防金额错配）？ | 防止「退款金额按错误订单计算」；强制会增加调用方负担 | 必填（推荐） | 高 |
| F3 | `amount` 是否允许调用方传？还是强制从订单表取？ | 决定接口是否可能被篡改金额 | 接口保留字段但服务端以订单表为准，不一致返回 `20005` | 高 |
| F4 | `20001` 语义是否从「订单不存在」扩展为「资源不存在」（含退款单、对账任务）？ | 影响 01 §2.5.6 错误码定义，需同步升版 | 扩展并更新 01 描述 | 中 |
| F5 | 事件推送目标：业务方 HTTP 回调，还是内部 MQ（Kafka/RocketMQ）？ | 影响 3.4 签名方案与重试实现 | 一期 HTTP 回调 + 内部 MQ 双写 | 高 |
| F6 | `eventSecret`（事件签名密钥）由谁管理、如何轮换？ | 影响 3.4 双密钥并行 | 网关侧统一管理，提供控制台轮换 | 中 |
| F7 | `attach` 是 JSON 字符串还是对象？长度上限？ | 影响序列化与渠道长度限制（微信 127 字符） | 保持字符串 ≤127 | 中 |
| F8 | `returnUrl` 是否需要域名白名单？白名单由谁维护？ | 防开放重定向 | 需要，配置化管理 | 中 |
| F9 | 退款单状态 `CLOSED` 何时使用？（渠道关闭退款单） | 目前渠道较少主动关闭退款，状态可能长期不用 | 保留但一期不产生 | 低 |
| F10 | `payment.abnormal` 是否对业务方推送，还是仅内部告警？ | 涉及业务方处理能力 | 推送 + 内部工单双通道 | 中 |
| F11 | `billType=FUND`（资金账单）是否一期就做？ | 资金账单用于核算手续费与结算，工作量 +30% | 一期只做 `TRADE`，FUND 二期 | 中 |
| F12 | 对账执行时点（09:00？）与 T+1 是否含节假日？ | 影响差异率与财务闭环 | 每日 09:00，节假日顺延 | 中 |
| F13 | `pageSize` 上限 100 是否够用（差异明细可能上万条）？ | 影响运营导出体验 | 保持 100，另提供异步导出 | 低 |
| F14 | 错误码用「5 位数字串」还是「语义化字符串」（如 `ORDER_NOT_FOUND`）？ | 影响日志可读性与前端维护 | 保持 5 位数字 + 文档映射（与 01 一致） | 低 |
| F15 | 是否需要 `tenantId` / `merchantId` 预留多主体扩展？ | 未来做多商户时避免破坏性变更 | 一期不加，预留请求头 | 低 |

---

## 6. 与 01 文档的一致性核对

### 6.1 一致性结论

| 核对项 | 01 定义 | 本文实现 | 结论 |
| --- | --- | --- | --- |
| 接口清单 | P1~P14，路径 `/v1/...` | 完全一致，未增删接口 | ✅ |
| 支付状态枚举 | `INIT` `PAYING` `PAID` `CLOSED` `REFUNDING` `REFUNDED`（6 个） | 完全一致，未新增 `PARTIAL_REFUNDED` / `REFUND_FAIL` | ✅ |
| 退款状态枚举 | `APPLIED` `PROCESSING` `SUCCESS` `FAIL` `CLOSED` | 完全一致 | ✅ |
| 错误码 | 25 条（`0` + 24 条：1xxxx 4 条、2xxxx 7 条、3xxxx 5 条、4xxxx 3 条、5xxxx 3 条、6xxxx 2 条） | 逐条沿用，未改名、未改语义 | ✅ |
| 金额单位 | 分（int64），CNY | 一致；元/分转换限定在适配层 | ✅ |
| 响应包络 | `success/code/message/requestId/traceId/channel/data` | 一致 | ✅ |
| 幂等与超时 | §2.5.7 表 | 逐接口复述一致（P4 按「查询类」处理，3s） | ✅ |
| 回调应答 | 微信 JSON `SUCCESS` / 支付宝纯文本 `success` | 一致 | ✅ |
| 事件与查询关系 | §2.7「不以回调为唯一依据」 | 扩展为第 3 章，明确「事件不可作为唯一依据」 | ✅ |

### 6.2 相对 01 的新增项（均为可选字段/新增事件，向后兼容）

| 类型 | 新增项 | 位置 | 兼容性 |
| --- | --- | --- | --- |
| 请求字段（可选） | `appId`、`reason`（P3/P5）、`totalAmount`（P5）、`billType`/`force`（P10）、`operator`/`remark`（P7）、`refresh`（P2/P6） | 第 2 章 | 可选，缺省行为明确，符合 01 §2.5.9「只增不删」 |
| 响应字段（可选） | `stale`、`queriedAt`、`closed`、`changed`、`previousStatus`、`syncSource`、`attemptCount`、`reused` | 第 2 章 | 新增字段，前端忽略即可 |
| 请求头（可选） | `X-App-Id` | 1.2 | 可选 |
| 事件类型 | `payment.abnormal`、`capability.changed` | 3.2 | 新增枚举值，消费方需默认分支 |
| 错误码使用 | `20001` 扩展到退款单/任务（待确认 F4） | 第 2 章 | 语义扩展，需 01 同步升版 |

> 建议：01 文档升 v0.1.1，把上述新增项登记到 §2.5 与变更记录，避免两份文档漂移。**在 F4 确认前，实现应按「`20001` 仅表示支付单不存在」编码**，其他资源缺失用 `10001` 兜底。

---

**文档结束 · v0.1 · 待评审**




