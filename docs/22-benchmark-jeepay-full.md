# 22 · Jeepay 全量精读与本项目对照

> 标杆步骤 5（承接 `18`(payment-gateway)、`19`(DaxPay)、`20`(汇总)、`21`(Kill Bill)）。
> 精读对象：[jeequan/jeepay](https://github.com/jeequan/jeepay)（原 `dromara/jeepay` 已 404，canonical 仓库是 `jeequan`；LGPL-3.0，6,588★）。
> 版本基线：`main` HEAD `e1ac908`（作者「大森林」，2026-10-01）。SB 3.3.7 + JDK17 + Spring Security + MySQL + Redis + MQ。
> 源码获取：`git clone --depth 1`，**全量下载**（517 个 Java 文件 / 9 个模块 / 6.5MB），非稀疏。
> 本文基于实际源码逐模块精读。**重要**：docs/03 是早期评审（结论基于更早版本），本次全量精读发现若干结论已过时，以本文为准——详见 §6 版本差异修正表。

---

## 1. 全貌：9 个模块的分工

| 模块 | Java 文件数 | 职责 |
|---|---|---|
| `jeepay-payment` | **249** | 支付网关核心：渠道适配、下单/退款/回调/分账/转账、补偿任务、MQ 通知 |
| `jeepay-core` | 74 | 公共实体、常量（CS）、枚举、工具类、请求/响应基类 |
| `jeepay-components` | 58 | MQ 可插拔组件（RocketMQ/ActiveMQ/RabbitMQ）、Redis、缓存抽象 |
| `jeepay-merchant` | 48 | 商户端 API + 商户后台 |
| `jeepay-manager` | 43 | 运营平台端 API + 管理后台 |
| `jeepay-service` | 44 | 业务 Service 实现（订单、商户、配置、通道表） |
| `jeepay-z-codegen` | 1 | 代码生成器 |

**定位判断**：这是**面向多商户的服务商支付中台**，不是单商户支付验证系统。它比本项目（`18`/`19` 里核对过：SB4.2 单体、H2、无 MQ）重一整档，直接照搬不现实；可借鉴的是**设计范式**（渠道注册、配置上下文、补偿策略），不是工程规模。

---

## 2. 渠道抽象层：9 接口 + 两级 Bean 路由

### 2.1 九个渠道 SPI 接口（`pay/channel/`）

| 接口 | 核心方法 | 用途 |
|---|---|---|
| `IPaymentService` | `getIfCode / isSupport / preCheck / customPayOrderId / pay` | 统一下单 |
| `IRefundService` | `refund / query` | 退款 + 退款查单 |
| `IPayOrderQueryService` | `query` | 支付查单 |
| `IPayOrderCloseService` | `close` | 关单 |
| `IChannelNoticeService` | `parseParams / doNotice / doNotifyOrderStateUpdateFail / doNotifyOrderNotExists` | 支付回调（区分同步 return / 异步 notify） |
| `IChannelRefundNoticeService` | 同上 | 退款回调 |
| `IDivisionService` | `bind / singleDivision / queryDivision` | 分账 |
| `ITransferService` | `transfer / query` | 转账 |
| `IChannelUserService` | `buildUserRedirectUrl / getChannelUserId` | 渠道用户 ID（JSAPI 场景） |

对照本项目：`PaymentChannelAdapter` 是**一个统一接口（10 个抽象方法 + 1 个默认方法 `defaultAppId`）**，Jeepay 是**按动作拆成 9 个接口**。两者各有取舍——Jeepay 让"只有查单能力的渠道"不必实现下单，本项目让"一个适配器看全能力"。docs/03 A1 判定本项目更收敛，这个判断成立。

### 2.2 两级 Bean 名路由（核心设计）

```
第一级：选择渠道
  wayCode(支付方式) → MchPayPassage(商户通道表) → ifCode(接口码)
  → SpringBeansUtil.getBean(ifCode + "PaymentService", IPaymentService.class)
  例：ALI_APP → 商户配置的通道 → alipay → "alipayPaymentService" Bean

第二级：渠道内选择支付方式
  AlipayPaymentService.pay() → PaywayUtil.getRealPaywayService(this, wayCode)
  → 反射 Class.forName(package + ".payway." + 驼峰类名) → getBean
  例：ALI_APP → Alipay 包下 "AliApp" 类
```

`PaywayUtil` 用**反射 + 包约定**：`wayCode` 转驼峰首字母大写拼成类名（`ALI_APP`→`AliApp`），从当前渠道实现类的同包 `payway/` 子包加载。新增支付方式 = 加一个实现类并保证类名符合约定，**调用方零改动**。

支付宝 payway 目录：`AliApp / AliBar / AliJsapi / AliOc / AliPc / AliQr / AliWap`（7 种方式）。CS 常量共定义 30+ 种 wayCode（微信/支付宝/银联/云闪付/聚合等）。

### 2.3 通道表与"路由"真相（修正 docs/03）

`docs/sql/init.sql` 的 `t_mch_pay_passage`：

```sql
UNIQUE KEY `Uni_AppId_WayCode` (`app_id`, `if_code`, `way_code`)
```

**这是三字段联合唯一键**，不是 docs/03 说的两字段——即同一应用同一支付方式**可以绑定多个不同 if_code**（多渠道）。

但 `MchPayPassageService.findMchPayPassage()` 的实际选择逻辑是：

```java
// 查出该 mchNo+appId+wayCode 的所有启用通道 → 按 ifCode 去重放入 map
// 再查 PayInterfaceDefine，getOne(state=启用 and ifCode in map.keySet(), false)
// → 返回第一个启用接口的通道
```

**结论**：Jeepay 有"多通道绑定"的数据模型，但运行时 `getOne(..., false)` **只取第一个启用接口**，并没有按费率/权重/轮询智能路由。SQL 注释里的"轮询表"在 Java 实现中未落地为动态轮询。这是"看起来有路由、实际是静态首选"的状态——比本项目（调用方直接指定 channel：`PaymentService.create` 在 `PaymentService.java:87`，`order.setChannel(request.channel())` 在 `:144`）只是多了一层可配置映射，称不上智能路由。

---

## 3. 支付链路：`AbstractPayOrderController` 编排

下单主流程（`ctrl/payorder/AbstractPayOrderController.java`）：

```
1. 校验 notifyUrl/returnUrl 协议（仅 http/https）
2. queryMchInfoAndAppInfo → MchAppConfigContext（商户+应用+配置缓存）
3. 收银台订单（QR_CASHIER）特殊分支：先建单入库，返回收银台 URL
4. findMchPayPassage(wayCode) → 选定通道
5. checkMchWayCodeAndGetService → IPaymentService Bean
6. genPayOrder → 订单入库（状态 INIT，未与上游交互）
7. paymentService.preCheck → 参数前置校验
8. paymentService.customPayOrderId → 渠道自定义单号（可空）
9. paymentService.pay → 调渠道，返回 UnifiedOrderRS
10. processChannelMsg → 处理渠道返回状态
11. packageApiResByPayOrder → 响应（带 appSecret 签名）
```

对照本项目：`PaymentService.create`（`PaymentService.java:87`）在 `resumeOrPrepay`（`:203`）直接 `channelRegistry.adapter(request.channel())`，**没有 wayCode→通道的映射层**。Jeepay 这层对单商户 APP 支付属于"不需要"，但若未来接多通道竞价/降级，`MchPayPassage` 的数据模型值得参考。

---

## 4. 回调链路：验签 + 三重交叉校验 + CAS（重点修正）

### 4.1 回调入口 `ChannelNoticeController`

- 同步跳转 `/api/pay/return/{ifCode}` 与异步 `/api/pay/notify/{ifCode}` 分开处理。
- 按 `ifCode + "ChannelNoticeService"` 取 Bean，调 `parseParams` 解析订单号，`doNotice` 返回 `ChannelRetMsg`。
- 异步回调状态更新（`:232-246`）：

```java
if(payOrder.getState() == PayOrder.STATE_ING) {
    if(CONFIRM_SUCCESS) updateOrderSuccess = payOrderService.updateIng2Success(...);
    else if(CONFIRM_FAIL) updateOrderSuccess = payOrderService.updateIng2Fail(...);
}
if(!updateOrderSuccess) return payNotifyService.doNotifyOrderStateUpdateFail(request);
```

### 4.2 CAS 实锤（修正 docs/03 A3 的笼统表述）

`PayOrderService.updateIng2Success`（`:76-86`）：

```java
return update(updateRecord, new LambdaUpdateWrapper<PayOrder>()
        .eq(PayOrder::getPayOrderId, payOrderId).eq(PayOrder::getState, PayOrder.STATE_ING));
```

**这是标准 CAS**（带 state 条件的 UPDATE，靠影响行数返回 boolean）。docs/03 A3 说"Jeepay 是 count 后 save、并发抛异常"——那指的是**下单时订单号生成**的竞态（`AbstractPayOrderController:104-106`），**不是回调状态更新**。准确结论应该是：

- 回调状态更新：Jeepay 用 CAS，与本项目 `casPaid`（`PaymentOrderRepository.java:40-48`）同级。
- 下单订单号：Jeepay 有 count-then-save 竞态（行业通病），本项目用唯一约束 + 幂等返回规避。

### 4.3 支付宝回调的三重交叉校验（**docs/03 结论已过时**）

`AlipayChannelNoticeService.doNotice`（`:105-148`）当前版本包含：

```java
// 1. 验签（证书 rsaCertCheckV1 或公钥 rsaCheckV1）
// 2. 业务字段交叉校验
String notifyOutTradeNo = jsonParams.getString("out_trade_no");
String notifyAppId = jsonParams.getString("app_id");
String notifyTotalAmount = jsonParams.getString("total_amount");
String expectedTotalAmount = AmountUtil.convertCent2Dollar(payOrder.getAmount());
if (!out_trade_no.equals(payOrder.getPayOrderId())
     || !app_id.equals(expectedAppId) || !amountMatch) {
    // 记 ERROR + 返回 SUCCESS 阻断重试 + 不更新状态
}
```

即**金额、app_id、订单号三重校验齐全**，且注释明确写了防"跨订单签名穿越 / 沙箱生产串扰"。这与 docs/03 A5/A6 记录的"Jeepay 回调无金额校验、无原始报文留档"矛盾——原因是**版本演进**：docs/03 评审的是更早版本，当前 HEAD `e1ac908` 已补上金额校验。

不过两点仍成立：
- **无原始报文留档**：没有类似本项目 `NotifyEventRecord`（`bodyHash/rawBody/headersJson/verifyResult/processStatus`）的持久化。
- **无死信机制**：商户通知最大次数后置 FAIL，无独立死信表（本项目有 `DEAD` 状态 + 配置化退避 + 死信记录）。

### 4.4 回调幂等的差异

Jeepay 回调幂等**靠 CAS state**（`eq state=ING`）+ 状态判断，没有独立的事件去重表/幂等键。本项目有 `NotifyEventRecord` + `dedupeKey=channel:eventId`（`NotifyService.java:94-123`）作为第一道闸，CAS 是最后一道闸。**本项目防御纵深更深**这个结论仍成立。

---

## 5. 退款链路：防超退实现（修正 docs/03）

`RefundOrderController`（`:95-118`）退款前置校验链：

```java
if(payOrder.getState() == 已全额退款) throw "订单已全额退款";
if(payOrder.getRefundAmount() + 本次 > payOrder.getAmount()) throw "超出可退余额";
if(存在在途退款 STATE_ING) throw "具有在途退款申请，请稍后";
if(sumSuccessRefundAmount >= 订单金额) throw "已完成全部退款";
if(sumSuccessRefundAmount + 本次 > 订单金额) throw "超出可退余额";
if(mchRefundNo 已存在) throw "商户退款单号已存在";
```

`RefundOrderService` 状态更新同样全用 CAS（`.eq(refundOrderId, ...).eq(state, ...)`），成功后 `payOrderMapper.updateRefundAmountAndCount` 累加退款额。

**结论修正**：docs/03 说 Jeepay"无累计防超退"**已过时**。当前版本有完整的累计防超退（成功退款额汇总 + 在途互斥 + 单号去重），与本项目 `RefundService`（`refundedAmount + 本次 <= paidAmount` 的 CAS 预占，`RefundService.java:126-140`）属同级实现。这跟 `18` 号里的 payment-gateway（确实无累计防超退）是**两个不同项目**，不能混为一谈。

---

## 6. 版本差异修正表（docs/03 早期结论 → 本文 HEAD `e1ac908` 实测）

| 结论项 | docs/03 早期记录 | 本次全量精读实测 | 性质 |
|---|---|---|---|
| 回调金额校验 | "无金额校验" | **有**金额/app_id/订单号三重交叉校验（`:122-148`） | 版本已补，早期结论过时 |
| 累计防超退 | "无" | **有**完整累计+在途+单号去重校验（`RefundOrderController:95-118`） | 版本已补 |
| 回调状态更新 | "count 后 save、并发抛异常" | **CAS**（`eq state=ING`）；竞态只在下单订单号生成 | 早期结论张冠李戴 |
| 通道唯一键 | `Uni_AppId_WayCode` 两字段"只能绑一个接口" | 实为 `(app_id, if_code, way_code)` **三字段**；可绑多通道，但运行时取第一个 | 摘要不精确 |
| 对账缺失 | 开源版无对账 | **仍无**（Java 全仓零命中，README 列为商业服务） | ✅ 结论成立 |
| 商户通知重试 | "6 次、30s 线性、无死信" | 精确验证：延迟 0/30/60/90/120/150s 线性，最大次数置 FAIL，无死信表 | ✅ 结论成立且更精确 |

> 教训：对标文档必须标注**版本基线**。docs/03 做成于早期，其"Jeepay 落后于本项目"的若干论据在当前版本已不成立——但**结论方向**（本项目在单商户赛道完整度高）不受影响，因为补齐的这些能力本项目本来就有。

---

## 7. 补偿、分账、通知：三个子系统的设计

### 7.1 补偿任务（对照本项目 CompensationJob）

| 任务 | 触发 | 逻辑 |
|---|---|---|
| `PayOrderReissueTask` | `@Scheduled(cron="0 0/1 * * * ?")` 每分钟 | 扫 `STATE_ING` 且创建时间 ≤ 当前-10分钟 的订单，分页 100 逐笔 `channelOrderReissueService.processPayOrder` 查单纠正 |
| `RefundOrderReissueTask` | 定时 | 退款单查单补偿 |
| `PayOrderExpiredTask` / `RefundOrderExpiredTask` | 定时 | 超时关单 |
| `ChannelOrderReissueService` | 被上面调用 | 按 `ifCode + "PayOrderQueryService"` 取 Bean 查单 |

对照本项目：`CompensationJob` **15s 一轮 + 订单满 120s**（本项目 `application.yml`），Jeepay 是 **60s 一轮 + 满 10 分钟**。本项目的"支付宝已成交却显示支付中"窗口更短（这也是之前修复的动机）。Jeepay 的可取点是**分页批处理**（100/页，避免一次性扫全表），本项目目前是全量扫描——数据量增长后可借鉴。

### 7.2 分账（docs/03 P2-8 二期参考项）

`PayOrderDivisionProcessService` + `t_pay_order_division_record`（含完整账号快照字段）：

- 分账基数 = 订单金额 - 商户手续费 - 已退款金额（`calMchIncomeAmount`）。
- 按比例分摊用 `AmountUtil.calPercentageFee(..., ROUND_FLOOR)` **向下取整**，最后一个接收者拿剩余额度，避免超出总额（金额溢出防护）。
- 状态机：`待分账/成功/失败/已受理` 四态，按渠道返回 `CONFIRM_SUCCESS/FAIL/WAITING` 更新。
- 支持分账接收者绑定（`IDivisionService.bind`）、结果查询（`queryDivision`）、补单任务（`PayOrderDivisionRecordReissueTask`）。

**结论**：这是本项目"明确不做"的合规取舍（`01 §1.7/§6.4`），但若二期做分账，`t_pay_order_division_record` 的**账号快照 + ROUND_FLOOR 分摊 + 四态**是成熟的数据模型参考（docs/03 P2-10 已列为二期评估项，本文坐实）。

### 7.3 商户通知（MQ 可插拔）

- `PayMchNotifyService`：订单进入终态才发通知，写 `mchNotifyRecord`（notifyCount=0）→ 发 MQ。
- `PayOrderMchNotifyMQReceiver`：消费→HTTP POST→成功置 SUCCESS；失败按 `currentCount*30` 秒延迟重发（0/30/60/90/120/150s），达上限置 FAIL。
- MQ 通过 `jeepay-components` 的 `IMQSender` 抽象，可切换 RocketMQ/ActiveMQ/RabbitMQ。

对照本项目：Outbox 事件 + 配置化固定档位退避 `10,30,60,300,900,3600,10800,21600` 秒（不是指数曲线；`EventService.retry` 在 `EventService.java:168-198`）+ DEAD 死信（`publish`/`doPublish` 在 `:53-117`）。注意一处实现细节：`max-attempts=8` 且 `attempts >= maxAttempts` 即置 DEAD，实际生效的等待档位是前 7 档（第 8 次失败直接进死信，最后一档 21600 秒目前不会用到）。**本项目的退避曲线和死信机制更强**；Jeepay 的优势是 MQ 解耦（通知不占业务线程），本项目是进程内事件泵（单实例够用）。

---

## 8. 双模式配置：普通商户 / 服务商

`MchAppConfigContext` 是配置上下文，一次查询缓存商户、应用、支付参数：

- `normalMchParamsMap` / `isvsubMchParamsMap`：按 ifCode 缓存两套参数（普通商户 / 服务商特约商户）。
- `isIsvsubMch()` 判断商户类型（`MchInfo.TYPE_ISVSUB`），渠道实现据此选择密钥来源（如支付宝回调取 isv 参数还是普通商户参数）。
- `getAlipayClientWrapper()` 等：按模式返回不同渠道客户端（服务商用 isvConfigContext 里的 client）。

这套"配置上下文一次装载、全链路复用"的设计，对标项目的 `ConfigContextQueryService`（缓存支付参数）是同构思路。本项目单商户，没有 isv 分支——**不借鉴**。

---

## 9. 与本项目逐项对照总表

| 维度 | Jeepay（HEAD e1ac908） | 本项目（Rilapay） | 判定 |
|---|---|---|---|
| 技术栈 | SB3.3.7 + JDK17 + MySQL + Redis + MQ + Spring Security | SB4.2 + JDK17 + H2 + 无 MQ | 不同档，本项目更轻 |
| 商户模型 | 多商户 + 服务商 + 多应用 | 单商户自用 | 本项目够用，不借鉴 |
| 渠道抽象 | 9 接口按动作拆 + 两级 Bean 名路由 | 1 个统一 SPI（10 抽象方法 + 1 默认方法） | 各有取舍，本项目更收敛 |
| 支付路由 | 通道表映射 + 静态首选（取第一个启用） | 调用方直接指定 channel | Jeepay 多一层可配置映射，非智能路由 |
| 回调验签 | RSA2/证书 + 金额/app_id/订单号三重校验 | RSA2 + app_id/金额/币种/关单校验 + 原始报文留档 + eventId 幂等 | 各有千秋，本项目留档+幂等更深 |
| 回调状态更新 | CAS（`eq state=ING`） | CAS（`where status in`） | **同级** |
| 退款防超退 | 累计+在途+单号去重 | CAS 预占（refundedAmount+本次≤paidAmount） | **同级** |
| 补偿查单 | 60s + 满10min + 分页100 | 15s + 满120s + 全量 | 本项目更快；Jeepay 分页可借鉴 |
| 商户通知 | MQ + 线性30s×6 + 无死信 | Outbox + 8 档配置化退避（前 7 档生效）+ DEAD | 本项目退避/死信更强；Jeepay MQ 解耦可取 |
| 对账 | **无**（商业版才有） | 有（downloadBill→解析→5类差异） | **本项目明确领先** |
| 分账 | 完整（账号快照+ROUND_FLOOR+四态+补单） | 明确不做（合规取舍） | 二期参考项 |
| MOCK 渠道 | 无 | 有（三态 + 不静默回落） | 本项目超配 |
| 沙箱/生产隔离 | 依赖配置切换 | 三态 + 能力查询显式标注 | 本项目更明确 |

---

## 10. 结论与可落地项

**总判断**：Jeepay 是成熟的多商户支付中台，工程规模远超本项目，但**在单商户支付验证这个赛道上，本项目的对账、MOCK 三态、回调留档与幂等、退避死信机制均不落后，部分领先**。docs/03 早期"Jeepay 落后的若干论据"在当前版本已过时（§6），但结论方向不变。

**真正可落地的（诚实标注优先级）**：

| 优先级 | 动作 | 依据 |
|---|---|---|
| P2 可选 | 补偿查单加**分页批处理**（避免数据量增长后全表扫描） | §7.1 Jeepay 100/页 |
| P2 可选 | 状态机迁移导出成图（与 `21` 号 Kill Bill 建议合并做） | `21` §4.1 |
| 二期评估 | 若做分账，参考 `t_pay_order_division_record` 的账号快照 + ROUND_FLOOR + 四态 | §7.2，对应 docs/03 P2-10 |
| 明确不做 | 多商户/服务商/MQ/Redis/分账 — 单商户过度设计 | §1、§9 |

结合 `20`/`21` 两号文档，跨四个标杆（payment-gateway、DaxPay、Kill Bill、Jeepay）的**唯一必做项曾是 fail-fast 开关**（`SecurityStartupCheck` 加 `production-hardening`，已于 2026-12-16 落地，默认关、`channel-mode=real` 时生效），其余均为 P2 可选或明确不做。这个结论经过四轮精读验证，稳定。

---

## 11. 关联文档

- 前序：`18`、`19`、`20`、`21`（四份精读/汇总）
- 基准评审：`03-open-source-payment-benchmark-review-v0.1.md`（本文 §6 修正其若干过时结论）
- 本项目对照源码：`PaymentService.java`（路由）、`RefundService.java`（防超退）、`ChannelNoticeController` 对应 `NotifyService.java`（回调）、`EventService.java`（退避死信）
- 决策清单：`20-benchmark-summary-and-action-list.md`（必做项 fail-fast）
