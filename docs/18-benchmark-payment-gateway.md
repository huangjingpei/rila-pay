# 开源网关逐项精读 · payment-gateway（Gitee）

> 关联文档：`03-open-source-payment-benchmark-review-v0.1.md`（初版对标评审）、`16-alipay-payment-refund-sequence.md`（本项目时序）、`02-unified-payment-api-v0.1.md`（本项目统一 API 设计）。
> 本文是「一步一步深入分析」的**第 1 步**：精读一个与本项目内核最像的开源网关，逐项对照，产出可借鉴结论。
> 所有结论基于**实际源码**，标注了文件路径与行号；克隆源码放在仓库外 `Downloads/rilapay-benchmark/payment-gateway/`，不进本项目 git。

## 0. 为什么先读它

| 项 | 值 |
|---|---|
| 项目 | `zwj291081961/payment-gateway`（Gitee，第四方支付网关） |
| 地址 | https://gitee.com/zwj291081961/payment-gateway |
| 技术栈 | Java 17 + Spring Boot 3 + Maven 多模块 + MyBatis-Plus + Redisson + MySQL 8 + Redis 6 |
| 许可 | Apache-2.0 |
| 规模 | **30 个 Java 文件**（小而完整，适合逐行读） |
| 渠道 | 支付宝 6 种 + 微信 6 种 + 银联 4 种，共 16 种支付方式 |
| 覆盖功能 | 统一下单 / 查询 / 关单 / 退款 / 回调验签 / 幂等 / 乐观锁 / 状态机 |

**选它的理由**：`docs/03` 里列出的 Jeepay/IJPay/pay-java-parent 要么太重（中台）、要么只是 SDK；而这个项目恰好是「**单体 + 统一 SPI + 状态机 + 幂等**」，正好对标本项目的 `channel/` + `domain/service/`。它的 README 还自带一份诚实的「生产化 TODO 清单」——看它**没做什么**比看它做了什么更有价值。

> 对照结论先行：它的**SPI 路由**比本项目优雅、值得抄；它的**回调金额校验、累计退款防超退、补偿查单**三处是空的，而这三点本项目都已实现——这是「抬头看方向」后最重要的收获：**我们不是落后，而是在关键安全项上已经走在前面**。

---

## 1. 整体结构（模块划分）

```
payment-gateway/
├── payment-core/      # 核心抽象：SPI 接口、实体、枚举、模型、路由、统一服务
│   └── com.fourthpay.core
│       ├── spi/PaymentChannelHandler.java      ← 渠道 SPI（6 个方法）
│       ├── service/PaymentChannelRouter.java   ← 策略注册中心
│       ├── service/PaymentGatewayService.java  ← 统一业务逻辑（核心，约 380 行）
│       ├── entity/PayOrderEntity.java          ← 订单实体（@Version 乐观锁）
│       ├── mapper/PayOrderMapper.java          ← SQL：乐观锁条件更新
│       └── enums/  (PayChannel / PayOrderStatus / RefundStatus)
├── payment-alipay/    # 支付宝适配器（1 个 Handler 覆盖 6 种场景）
├── payment-wechat/    # 微信适配器（APIv3，1 个 Handler 覆盖 6 种场景）
├── payment-unionpay/  # 银联适配器
└── payment-api/       # 对外 REST 入口 + DTO + 全局异常处理
```

对照本项目：`backend/.../channel/`（AlipayAdapter / WechatPayAdapter + GuardedChannelAdapter + ChannelCapability）+ `domain/service/`（PaymentService / RefundService / CompensationJob）。**模块划分思路一致**：渠道适配层与业务编排层分离。

---

## 2. 核心设计逐项精读

### 2.1 SPI 通道抽象 —— 本项目最值得抄的一点

`spi/PaymentChannelHandler.java` 定义 6 个方法，所有渠道必须实现：

```java
Set<PayChannelEnum> supportedChannels();   // 声明支持的渠道
PayResponse pay(PayRequest request);        // 发起支付
QueryOrderResponse query(String gatewayOrderNo, String channelOrderNo);  // 查单
boolean close(String gatewayOrderNo, String channelOrderNo);            // 关单
RefundResponse refund(RefundRequest request);                            // 退款
PayNotifyResult parseNotify(Map<String,String> params, String requestBody);  // 回调解析+验签
String buildNotifyResponse(boolean success);                             // 造渠道特定的回调应答
```

`service/PaymentChannelRouter.java:29-46` 用 Spring 注入的 `List<PaymentChannelHandler>` 自动建映射表：

```java
public PaymentChannelRouter(List<PaymentChannelHandler> handlers) {
    for (PaymentChannelHandler handler : handlers) {
        for (PayChannelEnum channel : handler.supportedChannels()) {
            handlerMap.put(channel, handler);   // 重复注册会告警并覆盖
        }
    }
}
```

**为什么优雅**：新增一个渠道 = 写一个 `implements PaymentChannelHandler` 的 `@Component`，在 `supportedChannels()` 里声明渠道码，**零改动核心服务**。这与 `docs/03` §B3 里 Jeepay 的「按 Bean 名约定取处理器」是同一思想的两种实现。

**对照本项目**：我们用 `ChannelCapability` + `AlipayAdapter`/`WechatPayAdapter` 实现 `PaymentChannelAdapter` 接口（10 个抽象方法 + 1 个默认方法 `defaultAppId`），能力查询驱动客户端环境切换（`SANDBOX/REAL`）。本项目的接口方法更贴合支付语义（含 `mode()` 返回渠道三态），但**没有一个统一的 `supportedChannels()` 注册表**——渠道是靠配置和能力探测决定的。这个差异源于定位：本项目是**单商户自用**（渠道固定），它的 SPI 是**多通道平台**（渠道可插拔）。**结论：它的方法清单（尤其 `buildNotifyResponse` 收归到渠道内）值得借鉴，注册表机制对当前项目非必需。**

### 2.2 幂等与并发控制 —— 双保险（Redisson 锁 + 乐观锁）

`PaymentGatewayService.pay()` 里：

1. **Redisson 分布式锁**：`lockKey = "pay:lock:" + merchantId + ":" + merchantOrderNo`，`tryLock(3, 10, SECONDS)`，拿不到就返回 `CONCURRENT_ERROR`（`:60-64`）。
2. **先查后建幂等**：锁内先 `selectByMerchantOrderNo`，有单直接返回既有结果（`:67-70`）。
3. **乐观锁**：订单实体带 `@Version version`，`PayOrderMapper.updateStatusWithVersion` 用 `WHERE status=? AND version=?` 做 CAS 更新（Mapper `:16-21`）。
4. **唯一索引兜底**：DDL 里 `uk_merchant_order(merchant_id, merchant_order_no)`、`uk_gateway_order_no`（init.sql `:44-45`）。

对照本项目：我们是**单实例 H2 文件库**，靠数据库 CAS（`casPaid`、`reserveRefundAmount`）+ 唯一索引实现幂等，**没有引入 Redis 分布式锁**。这是我们架构选型的刻意简化——单机部署下 Redisson 属于过度设计；但它的「**锁内先查后建**」思路与我们的 `Idempotency-Key` + 订单号唯一约束是同一目的。

> ⚠️ 注意它的一个真实缺陷：`pay()` 里 `handler.pay(request)`（打渠道）发生在 `@Transactional` 事务内且持锁（`:81`）。若渠道调用慢（如支付宝 504），事务和分布式锁都被长时间占用——这正是本项目**熔断 + 网关瞬时错误不计入熔断**（提交 `fe81310`）要解决的问题。它把渠道 I/O 放在事务里，是典型的可优化点。

### 2.3 回调处理 —— 有三处关键缺失（反衬本项目做对了什么）

`PaymentGatewayService.handlePayNotify()`（`:250-315`）流程：验签 → 加 `pay:notify:lock` → 查单 → 终态短路 → 乐观锁更新状态 → 返回应答。框架是对的，但对照本项目缺三样：

| 校验项 | payment-gateway | 本项目 | 影响 |
|---|---|---|---|
| **回调金额校验** | ❌ `parseNotify` 里解析了 `paidAmount`，`handlePayNotify` 直接写入，**从不与订单 amount 比对** | ✅ `applyPaymentNotify` 比对金额，不符则 `AMOUNT_MISMATCH` 告警 + 拒绝置 PAID（`PaymentService.java:447-458`；查单路径同规则在 `applyQueryResult` `:388-398`） | 它可能被伪造/错配金额的回调把订单标成已付 |
| **币种校验** | ❌ 无 | ✅ `CURRENCY_MISMATCH` 校验（`PaymentService.java:432-446`） | 它不防币种错配 |
| **退款回调独立处理** | ⚠️ `PayNotifyResult` 有 `refundNotify/refundAmount` 字段，但 `handlePayNotify` **只处理支付状态，完全没有退款回调分支**；退款单状态永不从 `PROCESSING` 更新为 `SUCCESS` | ✅ `applyRefundNotify` 完整处理，含 `send_back_fee` 本笔优先 / `refund_fee` 累计兼容、SUCCESS 幂等短路 | **它的退款会永久卡在处理中**——这正是 `docs/03` §P0-1 指出的同类问题 |
| **补偿查单兜底** | ❌ 无定时任务（README TODO 明确列为未完成） | ✅ `CompensationJob` 每 15s 扫超时 PAYING 单查单纠正 + `RefundCompensationJob` 对称处理退款 | 它的回调一旦不到，订单永远卡 PAYING |

> 这三处对照是本步最大收获：**支付系统真正的难点不在「发起支付」，而在「回调不可靠时的正确收敛」**。本项目的 `两条通道（回调主 / 查单备）+ CAS 收敛 + 终态短路` 设计，恰好补上了这个开源网关的空缺。

### 2.4 退款链路 —— 累计防超退缺失

`PaymentGatewayService.refund()`（`:160-215`）校验：

```java
if (refundAmount.compareTo(orderAmount) > 0)      // 只校验「单笔 ≤ 订单金额」
    throw REFUND_AMOUNT_EXCEED;
PayRefundEntity existRefund = selectByMerchantRefundNo(...);  // 只按退款单号查重
```

**问题**：一个订单可发起多笔不同的退款单（`merchantRefundNo` 不同），每笔都 ≤ orderAmount，但**累计可远超订单金额**。它没有本项目 `reserveRefundAmount` 的「已退 + 本次 ≤ 实收」CAS 预占（本项目 RefundService `:133-140`）。

对照 `docs/03` §P0-3：本项目曾修复过「退款并发校验无锁，可超退」，现在用支付单行的条件更新预占额度。这个开源项目**仍带着我们修过的同类 bug**——佐证了我们的修复方向是对的。

### 2.5 回调应答格式归渠道 —— 一个值得抄的小设计

`buildNotifyResponse(boolean)` 由各 Handler 自己实现：支付宝返回纯文本 `success`/`fail`（AlipayChannelHandler `:370-373`），微信返回 `{"code":"SUCCESS"}` JSON（WechatPayChannelHandler `:377-382`）。统一服务只管业务，**格式细节收归渠道**。本项目目前在 `NotifyApiController` 里集中处理应答，这个「收归渠道」的做法若将来接更多渠道可以考虑。

### 2.6 状态机

`PayOrderStatusEnum` 定义了 9 态（`PENDING/PROCESSING/SUCCESS/FAILED/CLOSED/REFUNDING/REFUNDED/PARTIAL_REFUNDED/EXPIRED`），但**没有外置状态转换表**，转换规则散落在 `if` 判断里（如终态判断在 `handlePayNotify` `:280-285`）。对照 `docs/03` §B2：Kill Bill 的「状态机外置为配置 + 导出 DOT 图测试」更优，本项目用的是 `PaymentStatus.isTerminal()` 内聚判断，处于两者之间。

---

## 3. 它诚实承认的缺口（README「生产化 TODO」）

README `:184-192` 自列未完成清单，与本项目对照：

| 它的 TODO | 本项目状态 |
|---|---|
| 商户鉴权（API Key + HMAC 签名） | ✅ 有 `X-Signature` RSA 校验 + 时间戳/nonce 防重放（`rilapay.security`） |
| 支付通知失败重试 | ✅ 有补偿查单 + 事件 Outbox 重投（非 24h MQ，但有等价收敛） |
| 对账功能（每日自动对账 + 异常告警） | ✅ 有 `ReconDailyJob` + `ReconService` + Vue 对账页 |
| 限流（Sentinel） | ✅ 有单用户 5 QPS / 单 IP 30 QPS 限流（`rilapay.limit`） |
| 监控（Prometheus + Grafana） | ⚠️ 有 `Metrics` 内存计数，无 Prometheus 面板 |
| 多渠道路由规则（按金额/时段选渠道） | ⚠️ 本项目渠道固定，非平台化场景，暂不需要 |
| 支付密码/风控接入 | ⚠️ 有基础额度校验，无独立风控引擎 |

**这张表是「抬头看方向」的核心产出**：这个被推荐的开源网关，其 TODO 清单上的**绝大多数项，本项目已经做完了**。我们在单体自用这个赛道上，工程完整度明显更高。

---

## 4. 本步结论与可落地建议

**它值得抄的（按优先级）**

1. **【高】`PaymentChannelHandler` 的 6 方法 SPI 清单**，尤其把 `buildNotifyResponse` 收归渠道内——若本项目未来接入第二种渠道形态，这是干净的扩展点。
2. **【中】`PaymentChannelRouter` 的 `List<Handler>` 自动注册表**——当前项目渠道固定无需，但可作为「能力查询」机制的备选重构方向。
3. **【低】回调应答格式归渠道**——减少 `NotifyApiController` 的渠道判断分支。

**它警示我们的（我们已做对，保持）**

- 不要把渠道 I/O 放进数据库事务 + 分布式锁里（它会）——本项目的熔断 + 异步回调收敛更稳。
- 回调必须校验金额/币种（它漏了）——本项目已有，勿在重构中退化。
- 退款回调必须独立处理、累计防超退（它漏了）——本项目的 `applyRefundNotify` + `reserveRefundAmount` 已覆盖。
- 补偿查单兜底不可省——它的 TODO 空着导致回调丢失即卡单，本项目 15s 补偿已解决实测的「支付中」问题。

**一句话定位**：`payment-gateway` 是一个**结构干净的入门级网关范本**，适合学 SPI 分层；但它在「回调可靠性 / 退款安全 / 对账」三块是空的——这三块恰好是本项目的强项。读它的最大价值，是**反向确认我们的实现没有走偏**。

> 下一步（步骤 2）：精读 DaxPay——它技术栈与我们最接近（Spring Boot 3.x），且有沙箱/生产隔离与对账模块，是「比我们重一档、但方向一致」的参照。
