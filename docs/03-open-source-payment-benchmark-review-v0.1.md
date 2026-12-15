# Rilapay 开源支付项目对标评审（v0.1）

> **版本说明（2026-12-16 复核）**：本文是 2026-12-12 的早期评审快照，代码基线为当时的 `e:\rilapay` 工作区。此后仓库已初始化为 git 仓库并持续演进（H2 三态渠道、支付宝沙箱、补偿 15s、熔断阈值 10、Vue 控制台等）。因此：① 文中行号与部分实现描述可能已漂移；② 涉 Jeepay 的若干结论（回调金额校验、累计防超退、回调 CAS）已过时，以 `docs/22-benchmark-jeepay-full.md` §6 的版本差异修正表为准；③ 当前代码-文档一致性以 `docs/13`–`22` 为准。

## 0. 文档信息

| 项 | 内容 |
| --- | --- |
| 文档编号 | 03（接续 `01-payment-requirements-v0.1.md`、`02-unified-payment-api-v0.1.md`） |
| 版本 | v0.1（对标评审核，评审用） |
| 状态 | Draft |
| 编写日期 | 2026-12-12 |
| 对标对象 | 6 个中国聚合支付/收银台项目 + 5 个国际支付平台/库/网关 |
| 被评对象 | `docs/01`、`docs/02` 两份设计文档 + `backend/`（Spring Boot 统一支付网关）+ `apps/`（Android / 微信小程序 / 支付宝小程序）实际代码 |
| 评审目标 | 用「别人怎么做」反证「我们哪里想错了、哪里还没做」，产出可执行修改清单 |
| 不在本文范围 | 源码级性能压测、许可证合规法律意见、渠道费率谈判、具体商业选型结论 |

### 0.1 核实方法与数据口径（先看这一节，再信结论）

本评审对「事实」的定义分三档，全文按档标注，不做混用：

| 档 | 含义 | 标注方式 |
| --- | --- | --- |
| 甲 | 我本人在 2026-12-12 通过 GitHub REST API 实际抓取 / 本地实际读取文件核对 | 直接陈述，附路径行号 |
| 乙 | 子代理按 commit 拉取全量源码后检索得到，附了文件路径，但未逐行复核 | 「据源码检索」 |
| 丙 | 只来自 README / 官方宣传，没有代码佐证 | 「据 README，待验证」 |

数据抓取口径（重要，避免误读）：

- star 数、许可证、语言、最后 push 时间，全部取自 `GET https://api.github.com/repos/{owner}/{repo}` 的 `stargazers_count` / `license.spdx_id` / `language` / `pushed_at` 字段，抓取日 **2026-12-12**。
- 「最后更新」统一用 `pushed_at`（任意分支最后 push），**不用**默认分支最新 commit 时间——两者会不一致（例如 jeepay 默认分支最新 commit 为 2026-10，而 `pushed_at` 为 2026-11-13）。
- star 是时点快照，随抓取日变化；本报告不复述任何未经抓取的「记忆值」。

复核中发现并已纠正的偏差（保留记录，作为数据可信度说明）：

1. `dromara/jeepay` **仓库不存在**（API 404），canonical 仓库是 `jeequan/jeepay`。
2. `jmdhappy/xxpay-master` 未能核实（API 未返回仓库对象），本文不使用其任何结论。
3. `medusajs/medusa` 首次抓取值是错的（37,749★ / 2026-12-10）。二次复核：**20,605★ / `pushed_at` 2023-11-23**，即该 GitHub 主仓已停止更新，本文按「停更样本」处理，不作为维护中的架构标杆。
4. `Javen205/IJPay` 首次 6,628★，复核 **6,626★**，以复核值为准。
5. `YunGouOS` 生态的 GitHub 仓库只是一个 89★ 的客户端 SDK，**没有网关源码**，不能作为聚合支付架构对标对象。

### 0.2 评审基线

- 代码基线：`e:\rilapay` 工作区当前状态（该目录**不是 git 仓库**，无 commit 可引用，无法给出版本号）。
- 构建与技术栈（甲）：`backend/pom.xml` 使用 Spring Boot **4.2.0** / Java **17**，依赖微信官方 `wechatpay-java` 0.2.17、支付宝官方 `alipay-sdk-java` 4.40.1107.ALL、zxing、gson；持久层 `spring-boot-starter-data-jpa` + **H2 文件库**（`application.yml` `jdbc:h2:file:./data/rilapay;MODE=MySQL`、`ddl-auto: update`）；**无** Redis、无 MQ、无 actuator/micrometer；`backend/src/test` **不存在**（评审后于 2026-12-12 补齐，见 §6.1）。
- 实现完成度（甲）：`01 §2.5.2` 的 **P1~P14 全部有对应 Controller 路由**（`PaymentApiController`、`RefundApiController`、`NotifyApiController`、`ReconApiController`、`CapabilityApiController`）；`ApiCode` 实际枚举 24 个错误码 + `0`，与 `01 §2.5.6` 表格条目一一对应。
- 文档基线：`docs/01` 共 7 章（§1.5 状态机、§2.3 数据模型、§2.5 契约、§2.6 签名、§2.7 回调、§2.8 幂等、§2.9 对账、§2.10 安全、§2.11 技术栈）；`docs/02` 共 6 章（ch1 约定、ch2 P1~P14、ch3 事件、ch4 示例、ch5 待确认、ch6 一致性）。

---

## 1. 对标对象：仓库事实清单

### 1.1 A 组：中国聚合支付 / 收银台

| 项目 | 仓库 | star | 最后 push | 许可证 | 语言 | 维护判断 |
| --- | --- | --- | --- | --- | --- | --- |
| Jeepay（计全） | https://github.com/jeequan/jeepay | **6,588** | 2026-11-13 | LGPL-3.0 | Java | 活跃，但发布放缓 |
| pay-java-parent | https://github.com/egzosn/pay-java-parent | **3,153** | 2026-05-19 | Apache-2.0 | Java | 接近停滞（7 个月无 push）；README 自述「目前仅是一个开发工具包（即 SDK）」 |
| IJPay | https://github.com/Javen205/IJPay | **6,626** | 2026-11-12 | Apache-2.0 | Java | 活跃（但它是渠道工具集，不是网关） |
| YunGouOS | https://github.com/YunGouOS/YunGouOS-PAY-SDK | **89** | 2024-08-14 | MIT | JavaScript | **停更 28 个月**，且仅为 SDK 示例 |
| XxPay | — | 未能核实 | — | — | — | API 未返回仓库对象，本文不使用 |
| dromara/jeepay | — | **仓库不存在（404）** | — | — | — | 以 `jeequan/jeepay` 为准 |

### 1.2 B 组：国际参考

| 项目 | 仓库 | star | 最后 push | 许可证 | 语言 | 维护判断 |
| --- | --- | --- | --- | --- | --- | --- |
| Hyperswitch | https://github.com/juspay/hyperswitch | **46,569** | 2026-12-11 | Apache-2.0 | Rust | 日更级活跃 |
| Kill Bill | https://github.com/killbill/killbill | **5,886** | 2026-12-05 | Apache-2.0 | Java | 活跃 |
| Payum | https://github.com/Payum/Payum | **1,923** | 2026-12-10 | MIT | PHP | 活跃（小步维护） |
| Sylius | https://github.com/Sylius/Sylius | **8,579** | 2026-12-04 | MIT | PHP | 活跃 |
| Medusa | https://github.com/medusajs/medusa | **20,605** | **2023-11-23** | MIT | TypeScript | **GitHub 主仓已停更**，仅作概念参考 |
| stripe-java | https://github.com/stripe/stripe-java | **1,019** | 2026-12-11 | MIT | Java | 活跃（SDK 风格参考） |

### 1.3 结论先行：谁值得逐行读，谁只能当反面教材

1. **中国阵营唯一值得逐行读的架构范本是 Jeepay**（6,588★，2026-11-13 仍有 push）。但必须知道一件事：**它的开源版没有对账模块**——全仓检索 `downloadBill`/`bill` 在 Java 代码中零命中，README 把「结算与对账」列为商业服务内容（据源码检索 + README）。把它当「对账标杆」会在评审现场被反问。
2. **IJPay 有 6,626★ 但没有统一支付抽象**：全仓检索不到 `interface IPay` / `abstract class BasePay` 之类契约，20 个模块是各渠道静态工具类（据源码检索）。star 高 ≠ 架构可借鉴，这条要写进结论，避免团队被 star 误导。
3. **pay-java-parent 的定位是 SDK 不是网关**，它自己有 README 原话背书（甲）；它的价值在「账单下载原语抽象」，不在订单/幂等/对账。
4. **国际阵营的抽象层两个正确答案**：Hyperswitch（路由 + 双层状态 + 可配置重试曲线）与 Sylius（表驱动双状态机，把「一次渠道请求」独立建模）。**Kill Bill 的价值是状态机外置为 XML 并可导出 DOT 图做测试**，这一点对我们最实用。
5. **Medusa 已被抓取数据证伪为「活跃项目」**：GitHub 主仓停在 2023-11-23。本文只在「provider 契约 + `validateOptions()`」这一条上引用其历史设计，不引用其当前维护状态。

---

## 2. ① 做得好或对等的点（简短，不展开）

| # | 我方资产 | 对标结论 |
| --- | --- | --- |
| A1 | `PaymentChannelAdapter` 统一 SPI（10 个抽象方法 + 1 个默认方法 `defaultAppId`），方法签名只出现统一模型，不暴露任何渠道 DTO（`backend/src/main/java/com/graddu/rilapay/channel/PaymentChannelAdapter.java`） | 与 Hyperswitch 的 per-flow trait、Medusa 的 `AbstractPaymentProvider` 属**同级抽象**；比 Jeepay「按动作拆成 9 个接口」更收敛（据源码检索）。对应 `01 §2.5.8` 已兑现 |
| A2 | 金额统一 `long` 存「分」（`domain/entity/PaymentOrder.java:52-59`），元↔分转换只在适配层用 `BigDecimal` 做（`channel/alipay/AlipayAdapter.java:428` 分→元 `BigDecimal.valueOf(cents,2).toPlainString()`；`:435` 元→分 `movePointRight(2).longValueExact()`） | 与 Jeepay（`Long` 分）方向一致，比 pay-java/IJPay（金额随渠道、含元字符串）严格。对应 `01 §2.6` 末段「元→分只用 BigDecimal」已兑现 |
| A3 | 状态迁移用 **CAS UPDATE** 实现：`casPaid`/`casClosed` 带 `where p.status in :from`，以影响行数判定（`domain/repository/PaymentOrderRepository.java:34-51`；调用点 `domain/service/PaymentService.java:267, 279, 319`） | **强于 Jeepay**（Jeepay 是 `count` 后 `save`，并发下抛「商户订单已存在」而非幂等返回，据源码检索）。对应 `01 §2.8`「影响行数为 0 即已处理」已兑现 |
| A4 | 事件 Outbox + 8 档退避 + 死信：`EventService.publish` 同事务写 `outbox_event`（`:53-101`），`retry` 达 `max-attempts` 置 `DEAD`（`:153-168`），退避曲线 `10,30,60,300,900,3600,10800,21600`（`src/main/resources/application.yml:64-65`） | 形态与 Hyperswitch 的 `pt_mapping_outgoing_webhooks` + `RETRIES_EXCEEDED` 一致，比 Jeepay（6 次、30s 线性、无死信）强（据源码检索） |
| A5 | 回调原始报文留档 + 去重键唯一：`NotifyEventRecord` 存 `bodyHash`/`rawBody`/`headersJson`/`verifyResult`/`processStatus`，重复插入捕获 `DataIntegrityViolationException`（`domain/service/NotifyService.java:87-108`） | Jeepay 只有 `notifyCount` 计数、无原始报文留档（据源码检索）。对应 `01 §2.3 pay_notify_event` 已兑现 |
| A6 | 对账真的做了下载+解析+逐笔比对：`ReconService.run` 调 `downloadBill` → `BillParser.parse` → 按 5 类 `DiffType` 落差异（`domain/service/ReconService.java:134-220`、`domain/service/BillParser.java:25-98`） | **Jeepay 开源版完全没有对账**；我方直接兑现 `01 §2.9`。这是本次对标里最硬的一个「我方领先」结论 |
| A7 | 渠道能力查询（P14）：`CapabilityService.query` + `ChannelRegistry.capabilities()`，MOCK 渠道显式在 `reasonMessage` 标注「不产生真实资金」（`domain/service/CapabilityService.java:37-49`） | Jeepay 无对应能力；这直接解决 `01 §1.3` 的「死按钮」问题，属**我方超配** |
| A8 | MOCK 渠道强制回落且绝不静默：`ChannelRegistry.build` 在 `channel-mode=real` 但参数缺失时 `log.error` 并回落，订单落 `channelMode`（`config/ChannelRegistry.java:47-76`） | Hyperswitch 只有 feature flag 的 `dummy_connector`，Jeepay 无 mock；我方在「误打真实资金」防护上更明确（据源码检索） |
| A9 | 微信平台证书自动更新已启用：证书模式下用 `RSAAutoCertificateConfig`，公钥模式下用 `RSAPublicKeyConfig`（`channel/wechat/WechatPayAdapter.java:98-108`） | 对应 `01 §2.10`「平台证书需支持定时下载更新」已兑现（官方 SDK 托管） |
| A10 | 对外请求签名串与文档一致：`METHOD\nURI(?query)\nts\nnonce\nsha256(body)`（`api/ApiSecurityFilter.java:87-89`）与 `02 §1.7` 完全一致 | 与 stripe-java `Webhook.constructEvent(..., tolerance)` 的「带时间窗防重放」思路同源 |

---

## 3. ② 值得借鉴的具体设计

格式：来源 → 它怎么做（含路径）→ 我们能落成什么样（含落点）。按「建议采纳优先级」排序。

### B1【高】把「一次渠道请求」独立建模（Sylius / Hyperswitch）

- **来源**：`Sylius/Sylius`（8,579★，2026-12-04）。
- **它怎么做**：Sylius 的 Payment 组件是**双状态机**——`Payment`（9 态）之外，把「对渠道发一次请求」单独建模成 `PaymentRequest`（5 态 `new/processing/completed/failed/cancelled`，4 个 transition），因此 `failed → processing` 可以合法重入（据源码检索：`src/Sylius/Bundle/PaymentBundle/Resources/config/app/workflow/sylius_payment.yaml`、`sylius_payment_request.yaml`）。Hyperswitch 同理：`IntentStatus`(19 值) 与 `AttemptStatus`(30 值) 双层，`AttemptStatus` 显式定义 `is_terminal_status()`（据源码检索：`crates/common_enums/src/enums.rs`）。
- **我们现状**：`01 §2.3` 设计了 `pay_attempt`（「一次下单可能多次尝试，便于归因」），但 `backend/src/main/java/com/graddu/rilapay/domain/entity/` 下**只有** `PaymentOrder/RefundOrder/ReconTask/ReconDiff/StatementFile/NotifyEventRecord/OutboxEvent`，**没有 attempt**。渠道返回的 `channelParamsJson` 直接挂在支付单上（`PaymentOrder.java:104-107`）。
- **我们能落成什么**：新增 `pay_attempt`（`attempt_id`、`out_trade_no`、`channel`、`prepay_id/code_url/trade_no`、`status`、`raw_response`、`created_at`），小状态机 `new→processing→completed/failed`，`failed` 允许再入 `processing`；支付单只保留 `current_attempt_id`。收益：①「换渠道/重试」归因从日志搬进表；② `channelParamsJson` 不再被覆盖，避免「重试后前端拿到的仍是旧参数」；③ 直接对齐 `01 §2.3`。

### B2【高】状态机外置为配置表 + 导出状态图做测试（Kill Bill）

- **来源**：`killbill/killbill`（5,886★，2026-12-05，Apache-2.0）。
- **它怎么做**：状态机写在 XML：转移条件为 `(initialState, operation, operationResult) → finalState`，`operationResult ∈ {SUCCESS, FAILURE, PENDING, EXCEPTION}`，共 8 个子状态机（`BIG_BANG/AUTHORIZE/CAPTURE/PURCHASE/REFUND/CREDIT/VOID/CHARGEBACK`）；`TenantStateMachineConfigCache` 支持租户级覆盖；`TestDefaultStateMachineConfigDOTGenerator` 把状态机导出 DOT 图供评审/回归（据源码检索：`payment/src/main/resources/org/killbill/billing/payment/PaymentStates.xml`、`payment/src/test/.../TestDefaultStateMachineConfigDOTGenerator.java`）。
- **我们现状（甲，这一条是我方当前最「假」的地方）**：`PaymentStatus` 里确实写了一张迁移表 `ALLOWED`（`domain/enums/PaymentStatus.java:19-27`）和 `canTransitionTo()`（`:29-31`），但**全仓检索没有任何调用点**——它是死代码。真实迁移校验完全由各个 `casXxx` 方法的 `where status in (...)` 集合承担（`PaymentOrderRepository.java:28-51`），也就是说 `01 §1.5` 的「状态迁移约束表」在代码里**没有被任何单一位置表达**。
- **我们能落成什么**：把 `01 §1.5` 那张表变成**唯一事实来源**——要么 YAML 外置（`states × event × result → next`），要么至少让 `canTransitionTo()` 成为 `casXxx` 的前置断言并在单测里导出 DOT/状态矩阵，与 `01 §1.5` 图做**自动比对**。这样「文档与代码漂移」这件事才有机制拦住，而不是靠评审。

### B3【高】渠道装配用注册表，而不是 if/else（Jeepay）

- **来源**：`jeequan/jeepay`（6,588★）。
- **它怎么做**：9 个渠道接口（`IPaymentService`/`IRefundService`/`IPayOrderQueryService`/`IPayOrderCloseService`/`IChannelNoticeService`/`IChannelRefundNoticeService`/`IDivisionService`/`ITransferService`/…），调用方按 **`ifCode + "后缀"` 取 Spring Bean**，例如 `SpringBeansUtil.getBean(ifCode + "PaymentService", IPaymentService.class)`；新增渠道 = 新增一套实现类 + 保证 Bean 名以 ifCode 开头，调用方零改动（据源码检索：`jeepay-payment/src/main/java/com/jeequan/jeepay/pay/ctrl/payorder/AbstractPayOrderController.java:291`、`.../ChannelNoticeController.java:81`）。
- **我们现状**：接口注释写着「新增渠道 = 新增一个实现 + 注册，网关/业务/前端不改」（`channel/PaymentChannelAdapter.java:24-25`），但装配处是三元表达式（甲）：

```java
// config/ChannelRegistry.java:61-62
PaymentChannelAdapter real = channel == Channel.WECHAT
        ? new WechatPayAdapter(properties) : new AlipayAdapter(properties);
```

  且配置校验也是 if/else（`ChannelRegistry.java:84, 103`）。**新增一个渠道必须同时改三处**：`Channel` 枚举、`ChannelRegistry.build()`、`ChannelRegistry.missingConfig()`。注释承诺与代码实现自相矛盾。
- **我们能落成什么**：`List<PaymentChannelAdapter>` 构造器注入 → `Map<Channel, PaymentChannelAdapter>`；`missingConfig` 下放为 `PaymentChannelAdapter.validateConfig()`。新增渠道只加实现类，`01 §2.5.8`「不改网关」才算成立。

### B4【中】渠道配置合法性由渠道自己校验（Medusa）

- **来源**：`medusajs/medusa`（注意：主仓已停更，此处只引用其历史设计）。
- **它怎么做**：`AbstractPaymentProvider` 规定 `static identifier` + **`static validateOptions()`**，配置合法性由 provider 自证；配置装配在 module loader 里完成（据源码检索：`packages/core/utils/src/payment/abstract-payment-provider.ts`）。
- **我们能落成什么**：见 B3 的后半段。这是同一件事的另一半：**注册表不应该知道微信需要「APIv3 密钥 32 位」**。

### B5【中】回调查询做「未验签流量」独立限流（Hyperswitch）

- **来源**：`juspay/hyperswitch`（46,569★）。
- **它怎么做**：入站 webhook 分四层：`incoming` / `source_verification` / `ip_verification` / **`unverified_rate_limit`**——未通过验签的流量走独立限流桶，避免伪造流量打穿（据源码检索：`crates/router/src/core/webhooks/unverified_rate_limit.rs`）。
- **我们现状（甲）**：`/v1/notify/*` 被 `ApiSecurityFilter` 显式排除（`api/ApiSecurityFilter.java:38-41`），入口**没有任何限流**；而验签失败时会先落一条 `NotifyEventRecord` 再抛异常（`domain/service/NotifyService.java:49-53`）——即「每个伪造请求 = 一次 DB 写入」。这是一个可被低成本放大的写放大面。
- **我们能落成什么**：按 `channel + 来源 IP` 令牌桶；验签失败先计数、超阈值直接 429 **且不落库**（或只采样落库）。对应 `01 §2.5.7` P8/P9 行的「独立配额，按渠道/IP 限速」——文档写了，代码没做。

### B6【中】出站事件死信要有「可查询 + 可重投」入口（Hyperswitch）

- **来源**：Hyperswitch。
- **它怎么做**：超出重试曲线后写 `business_status=RETRIES_EXCEEDED`，该状态**可由 API 查询并重投**，重试曲线按接收方配置（据源码检索：`crates/router/src/workflows/outgoing_webhook_retry.rs`）。
- **我们现状（甲）**：`OutboxStatus` 有 `PENDING/PUSHED/DEAD`，`EventService.retry` 会把事件置 `DEAD` 并 `log.error`（`domain/service/EventService.java:157-160`），但**没有任何对外接口能查/能重投死信**，只能看日志或翻库。
- **我们能落成什么**：`POST /v1/events/{eventId}/redeliver`（把 `DEAD` 重置为 `PENDING` 并把 `nextRetryAt` 置现在）。这属于 `02 §3.5` 的补充条款，不新增枚举、不改现有语义。

### B7【低】账单类型抽象带上「格式/编码/日期模式」（pay-java-parent）

- **来源**：`egzosn/pay-java-parent`（3,153★，Apache-2.0）。
- **它怎么做**：`PayService.downloadBill(Date, BillType)` + `BillType` 接口抽象 `getType/getDatePattern/getFileType/getCustom`，为不同渠道的账单类型/日期格式/文件类型留位（据源码检索：`pay-java-common/.../api/PayService.java`、`bean/BillType.java`）。
- **我们现状**：已有 `BillCommand/BillResult`（`channel/model/BillCommand.java`、`BillResult.java`）与 `BillType` 枚举（`domain/enums/BillType.java`），但**账单的日期格式与文件格式仍硬编码在 `BillParser`** 里（`domain/service/BillParser.java:44` 用 `line.startsWith("交易时间")` 判定微信表头、`:53` 用 `总交易单数` 判结束、`:79-87` 按「业务类型含退款」拆支付宝行）。
- **我们能落成什么**：把「表头特征 / 汇总行标志 / 退款行判定 / 编码 / 分隔符」声明在适配层（`BillType` 或新增 `BillFormat`），`BillParser` 只做通用解析。收益：新增渠道对账不用改公共解析器。

### B8【低】幂等做成中间件，并允许调用方显式给键（Payum / stripe-java）

- **来源**：`Payum/Payum`（1,923★）、`stripe/stripe-java`（1,019★）。
- **它怎么做**：Payum 有 `IdempotencyMiddleware` + `IdempotencyStoreInterface`，另有 `EndlessCycleDetectorMiddleware`、`CapabilityGuardMiddleware`（据源码检索：`src/Payum/Core/CoreGatewayFactory.php`）。stripe-java 把 `RequestOptions.idempotencyKey` 做成一等公民并校验长度/字符（据源码检索：`src/main/java/com/stripe/net/RequestOptions.java`）。
- **我们现状（甲）**：`02 §1.2` 已定义 `Idempotency-Key` 头「缺省取 X-Request-Id；同键 24h 内返回首次结果」；代码里 `ApiSecurityFilter` **读了**这个头，但只做了一件事——同键不同 body 报 `10001`（`api/ApiSecurityFilter.java:72-79`），**没有「同键返回首次结果」的存储与重放**，且该 Map 超过 10000 条会被整体 `clear()`（`:127-129`）。
- **我们能落成什么**：见 D4。这条的价值不在「加功能」，而在「文档已承诺、代码半实现」——半年后一定会有人在联调时踩到。

### B9【低】每个渠道强制带一个契约测试（Hyperswitch / Payum）

- **来源**：Hyperswitch（`connector-template/test.rs` 强制新渠道带单测）、Payum（`Skeleton/Tests/SkeletonGatewayTest.php`）、Sylius（Behat 场景）。
- **我们现状**：`pom.xml` 引入了 `spring-boot-starter-test`（`backend/pom.xml:83-87`），但 **`backend/src/test` 目录不存在**，零测试类（评审后于 2026-12-12 补齐 `PaymentFlowIntegrationTest` 12 个用例，见 §6.1；契约测试基座这名目仍未兑现）。`01 §2.5.8` 明确要求「每个 adapter 跑同一套契约测试（相同输入 → 相同统一输出/错误码），并覆盖 Mock 应答与异常分支（见 4.4 的 C-29/C-30）」——**这条承诺仍 100% 未兑现**。
- **我们能落成什么**：`channel/mock/MockPlatform` + `MockLedger` 已经是很好的资产（能模拟收银台动作、账本、延迟），把它改成 `src/test` 的**契约测试基座**：一个 `ChannelAdapterContractTest` 抽象基类，对 `WECHAT/ALIPAY/MOCK` 三个实现跑同一组断言（下单→查单→关单→退款→退款查询→回调解析→账单解析，含 30002/30003/30004 分支）。

### B10【可选】路由能力（Hyperswitch）——二期再做，但现在要留字段

- **来源**：Hyperswitch 静态 4 类（`Single`/`Priority`/`VolumeSplit`/`Advanced`(Euclid DSL)）+ 动态 3 类（成功率/淘汰/合约，走 gRPC），路由结果与算法**连同订单一起持久化**（据源码检索：`crates/api_models/src/routing.rs`、`crates/hyperswitch_domain_models/src/routing.rs`）。
- **我们现状（甲）**：`channel` 由调用方在请求体里指定，`PaymentService.create` 直接 `channelRegistry.adapter(request.channel())`（`domain/service/PaymentService.java:124`），**没有任何路由层**。Jeepay 有 `t_mch_pay_passage(app_id, if_code, way_code, rate)` 且唯一键 `Uni_AppId_WayCode`（一个应用的同一支付方式只能绑一个接口），费率在订单上快照（据源码检索）。
- **我们能落成什么**：一期不做路由是**合理取舍**（单商户单渠道），但建议现在就在 `pay_order` 留 `route_algorithm`/`fee_rate` 两个可空字段并在下单时写入快照。理由：等到多渠道竞价/降级切换时再补，历史订单无法回填，对账就无法解释「为什么这笔走微信而不是支付宝」。

---

## 4. ③ 遗漏与风险

### 4.1 P0（必须在一期内修，属「文档承诺 vs 代码实现」的硬冲突）

> 本节三条 P0 已于 2026-12-12 全部修复（状态、代码位置与回归测试见 §6.1）；下面的证据链保留为修复前的现场记录，便于回溯与复核。

#### P0-1 回调重投被幂等短路吞掉，退款侧会永久卡在 `PROCESSING`

- **证据链（甲，四段拼起来才是问题）**：
  1. 去重判定**不带状态条件**：`if (notifyRepository.existsByDedupeKey(dedupeKey)) return;`（`domain/service/NotifyService.java:56-60`），而 `existsByDedupeKey` 就是 `boolean existsByDedupeKey(String)`（`domain/repository/NotifyEventRecordRepository.java:10`）。
  2. 处理失败时把记录置 `FAILED` 后**继续往上抛**（`NotifyService.java:81-84`），Controller 返回非 2xx 让平台重试（`api/NotifyApiController.java:37-43, 54-57`）。
  3. 平台重投**同一个 `eventId`** → 第 1 步 `exists` 命中 `FAILED` 记录 → 直接 `return` → Controller 返回成功 → **平台停止重试**。
  4. 补偿只覆盖支付、**不覆盖退款**：`CompensationJob.scan()` 只有两个循环——`pendingForCompensation()` 查单纠偏、`expiredUnpaid()` 超时关单（`domain/service/CompensationJob.java:29-50`），没有任何退款补偿。
- **触发条件**：①支付回调首次处理抛 `ApiException`（金额暂时不一致、DB 瞬时故障、事件写失败）；②退款成功回调首次处理抛异常。
- **后果**：①支付侧虽然后续能被 `CompensationJob` 用「查单」救回来，但 `NotifyEventRecord` 永久停在 `FAILED`，争议时回溯会看到「平台回调失败且再未成功」，与事实不符；②**退款侧无补偿，退款单永久停在 `PROCESSING`**，而 `recalculateOrder` 只在退款成功/失败时被调用（`domain/service/RefundService.java:251-267` 的调用点都在 `finish/fail` 之后），于是 `pay_order.refundedAmount` 也不再更新，最终只能靠 T+1 对账以 `REFUND_MISMATCH` 的形式暴露出来——**从资金角度看是「钱退了、账没减」**。
- **为什么这是 P0 而不是 P1**：它使 `01 §2.7` 第 4 条（平台重试 + 主动查单兜底）里的「平台重试」这一半**主动失效**，而文档把它当成了主要防线之一。
- **替代方案**：见 D4。

> **修复状态：已修复（2026-12-12）**。`NotifyService.claim()` 改为「按处理状态短路」：仅 `PROCESSED`/`IGNORED`/`DEAD` 直接应答成功；`FAILED` 与停留超过 30s 的 `PROCESSING` 允许平台重投后重新处理（`attempts` 累加，超过 5 次置 `DEAD` 并 `log.error` 告警）。
> 代码位置：`domain/service/NotifyService.java`（`handle` / `claim` / `markDead`）、`domain/entity/NotifyEventRecord.java`（新增 `attempts` 字段）、`domain/repository/NotifyEventRecordRepository.java`（`findByDedupeKey` / `incrementAttempts`，删除 `existsByDedupeKey`）。
> 回归测试：`backend/src/test/java/com/graddu/rilapay/PaymentFlowIntegrationTest.java#failedCallbackIsReprocessedOnRedelivery`、`#repeatedFailedCallbackGoesDeadAfterMaxAttempts`。
> P0-1b（退款补偿）同步落地：新增 `domain/service/RefundCompensationJob.java`（`initialDelay=25s`，与支付补偿同频），`RefundService.pendingForCompensation` 扫超时 `PROCESSING` 退款单、`compensate` 调 `queryRefund` 纠偏并 `recalculateOrder` 重算支付单累计退款额；配置项 `rilapay.compensation.refund-timeout-seconds`（默认 120）。回归测试：`#stuckProcessingRefundIsReconciledByCompensation`。

#### P0-2 下单并发撞唯一索引，返回 5xx 而不是既有订单

- **证据（甲）**：`PaymentService.create` 先 `findByOutTradeNo` 判不存在，再 `new PaymentOrder()` + `save`（`domain/service/PaymentService.java:79-122`）；`outTradeNo` 有 `unique = true`（`domain/entity/PaymentOrder.java:33-34`）；全类**没有** `DataIntegrityViolationException` 捕获（对比：回调侧反而捕获了，`NotifyService.java:102-107`）。
- **触发条件**：同一 `outTradeNo` 两个并发请求同时走「不存在」分支。
- **后果**：后到者在事务提交时抛唯一约束冲突 → `GlobalExceptionHandler` 归为 `SYSTEM_ERROR`（`common/GlobalExceptionHandler.java:60`）→ 调用方拿到 500，**但订单其实已创建成功**。调用方按「失败」处理并换号重试，就会产生**两笔预支付**（同一业务两笔渠道单）。这直接违反 `01 §2.8` 表格第一行「重复提交返回同一支付单」。
- **注**：Jeepay 有同类问题（据源码检索：`AbstractPayOrderController.java:104-106` 的 count-then-save），说明这是行业通病——但这不构成我们保留它的理由，因为**我们在文档里承诺得比 Jeepay 更明确**。
- **替代方案**：`insert` 撞唯一键即 `catch (DataIntegrityViolationException)` → 回读 `findByOutTradeNo` → 走既有的「已存在」分支返回首次结果。

> **修复状态：已修复（2026-12-12）**。`PaymentService.create()` 不再先查后插：不存在时直接 `insertOrder()`（`saveAndFlush`）并捕获 `DataIntegrityViolationException` 回读既有单，随后统一走 `resumeOrPrepay()`（一致性校验 → 状态分支 → 幂等返回首次结果或发起预支付）；同一 `outTradeNo` 的并发请求在进程内按订单号分片加锁串行，避免各自调一次渠道产生两笔预支付单。`create` 不再包一层大事务，落单先提交、渠道调用在后。
> 代码位置：`domain/service/PaymentService.java`（`create` / `insertOrder` / `resumeOrPrepay` / `lockOf`）。
> 回归测试：`PaymentFlowIntegrationTest#concurrentSameTradeNoCreatesSingleOrder`（4 并发同号，全部 2xx、库内只有一笔单、渠道参数完全一致）。

#### P0-3 退款并发校验无锁，可超退

- **证据（甲）**：`RefundService.create` 先 `sumRefundAmount`（含 `APPLIED/PROCESSING/SUCCESS`）再比较 `inFlight + 本次 > paidAmount`（`domain/service/RefundService.java:97-103`），**中间没有行锁、没有 CAS**；随后直接 `save(refund)`（`:117`）再调渠道（`:121`）。`PaymentOrder` 虽有 `@Version`（`PaymentOrder.java:112-113`），但退款链路**没有使用**乐观锁（只有 `refundRepository.casAttempt` 用于重试，`RefundOrderRepository.java:43-49`）。
- **触发条件**：同一支付单，两个**不同** `outRefundNo` 并发申请退款。
- **后果**：两边都读到相同的 `inFlight`，都判定「未超限」，累计退款 > 实收。资金侧无法追回，只能人工。
- **替代方案**：`UPDATE pay_order SET refunded_amount = refunded_amount + :amt WHERE out_trade_no = :no AND refunded_amount + :amt <= paid_amount`，以影响行数判定；或 `SELECT … FOR UPDATE` 锁支付单行；或对 `outTradeNo` 做分布式锁（`01 §2.8` 本来就要求 Redis 订单维度锁，代码未实现）。

> **修复状态：已修复（2026-12-12）**。采用第一种（CAS 预占）：`RefundService.create()` 在汇总校验之后调用 `reserveRefundAmount(outTradeNo, amount)`，`UPDATE` 带 `refunded_amount + :amt <= paid_amount` 条件，影响行数为 0 即返回 `20006`；汇总校验退化为「给可读错误信息」的预检。退款单落库与状态迁移后统一 `recalculateOrder` 重算累计额，失败金额自动释放预占。跨实例的分布式锁（P1-8 同源问题）仍未做。
> 代码位置：`domain/repository/PaymentOrderRepository.java#reserveRefundAmount`、`domain/service/RefundService.java#create`。
> 回归测试：`PaymentFlowIntegrationTest#concurrentRefundsCannotExceedPaidAmount`（4 并发各 100 元退 199 元单，只有 1 笔成功、其余 `20006`，累计退款 ≤ 实收）。

### 4.2 P1（一期收尾前应处理）

| # | 风险 | 触发条件 | 后果 | 证据（甲） |
| --- | --- | --- | --- | --- |
| P1-1 | `REFUND_FAIL` 是**不可达枚举值**：`recalculateOrder` 只会写 `PAID/REFUNDING/REFUNDED` | 退款失败 | `01 §2.5.5` 声明「`REFUND_FAIL` 可重试」、`01 §1.5` 画了 `REFUNDING → REFUND_FAIL` 迁移，但代码永远产生不出该状态 → 前端按文档写的 `REFUND_FAIL` 分支是死分支，运维也无法按状态筛「退款失败单」 | `domain/service/RefundService.java:258-266`；全仓无任何写入 `PaymentStatus.REFUND_FAIL` 的语句。**已处理**：删除该枚举并同步 `01/02/09` 字典（见 §6.1） |
| P1-2 | 状态迁移表是**死代码**：`ALLOWED` + `canTransitionTo()` 无调用点 | 任何人以为迁移已被统一校验 | 迁移正确性只由分散的 `where status in (...)` 保证，「新增一条迁移」与「改一处 CAS」不联动，`01 §1.5` 与代码必然漂移 | `domain/enums/PaymentStatus.java:19-31`；全仓检索无调用。**已处理**：删除（见 §6.1） |
| P1-3 | 对账差异**没有闭环写接口** | 出现 `AMOUNT_MISMATCH`/`CHANNEL_ONLY` | `HandleStatus` 定义了 `PENDING/AUTO_FIXED/MANUAL_FIXED/IGNORED`（`domain/enums/HandleStatus.java`），但 `ReconApiController` 只有 5 个端点（`POST /v1/recons`、`GET /v1/recons/diffs`、`GET /v1/recons/{taskId}`、`GET /v1/statements/{billDate}`、`GET .../download`，`api/ReconApiController.java:33,39,51,57,65`），**没有任何「处理差异」的写接口** → 差异永远 `PENDING`。`01 §2.9` 要求「自动修复 → 人工复核 → 财务确认 → 归档，全部留痕」，`01 §2.3` 要求「差异必须闭环，不允许挂着」——两条都未兑现 | 同上 |
| P1-4 | 退款**不逐笔比对** | 一个支付单多次部分退款；或退款成功但本地未收回调 | 比对只有两个聚合口径：`order.paidAmount` vs 账单金额、`order.refundedAmount` vs 账单退款合计 → 无法定位到具体 `outRefundNo`，也发现不了「退款单仍 PROCESSING 但渠道已退」。且 `DiffType` 五类里没有「退款本地有渠道无/渠道有本地无」的细分 | `domain/service/ReconService.java`（`refundDiff`）、`domain/service/BillParser.java`（`BillRecord.refundDetails`）。**已处理**：账单带退款单号（微信 `商户退款单号`、支付宝 `退款批次号/请求号`）时按 `outRefundNo` 逐笔比对，能识别「本地有渠道无 / 渠道有本地无 / 金额不符」，账单不含明细时退回聚合口径；仍复用既有 `REFUND_MISMATCH` 类型，未新增枚举（见 §6.1） |
| P1-5 | 限流/熔断/降级 L0~L3 **全部未实现** | 流量突增或渠道故障 | `40003 RATE_LIMITED` 定义了但**从未被抛出**；无熔断器；无 `pay_switch(channel, scene, enabled)`。`01 §2.5.7` 的「单用户 5 QPS/单 IP 30 QPS」只有文档 | `common/ApiCode.java:31`。**已部分处理**：`api/RateLimitFilter`（单 IP 30 QPS / 单调用方 5 QPS，超限 429 + `40003` + `Retry-After`）、`config/ChannelCircuitBreaker` + `channel/GuardedChannelAdapter`（连续失败熔断，熔断期返回 `50002`）已落地；**未做**：`pay_switch` 止损开关、L0~L3 降级编排（见 §6.1.2） |
| P1-6 | 3 个错误码确认「定义了但永不抛出」，另有 1 个待验证 | — | `40002 RISK_REJECTED`、`40003 RATE_LIMITED`、`50003 PROCESSING` 全仓检索只命中定义、无抛出点；`30003 CHANNEL_TIMEOUT` 是否被适配层使用尚未逐个 adapter 核对（见附录 B 的 V1） | `common/ApiCode.java:30-35`。**已部分处理**：`40003` 现由限流器抛出；`40002`/`50003` 仍只定义不抛出（一期不引入「风控拒绝」与「异步处理中」语义，保留枚举以免改字典，见 §6.1.2） |
| P1-7 | nonce 与幂等键存**进程内存** | 多实例 / 负载均衡 | 重放请求打到另一实例即绕过 nonce 校验；`idempotencyKeys` 超 1 万条整体清空 → 已用过的键会「复活」。`01 §2.10` 的「timestamp + nonce + 签名」在多实例下不成立 | `api/ApiSecurityFilter.java`。**已修复**：新增 `api_nonce` / `api_idempotency` 两表 + 唯一索引，落库去重，按 TTL 由 `domain/service/SecurityRecordCleanupJob` 清理，不再有「整体清空」（见 §6.1） |
| P1-8 | 定时任务**无分布式互斥** | 多实例部署 | `@Scheduled` 在两个节点各跑一遍（`domain/service/CompensationJob.java:24`、`domain/service/EventService.java:104`）→ 渠道查单量翻倍（可能触发渠道 QPS 处罚）、超时关单重复调用、事件重复投递 | 同上，全仓无 ShedLock/DB 租约 |
| P1-9 | 事件 `sequence` 由「同单最大序号 + 1」生成，`publish` 靠 `synchronized` 兜 | 多实例 | `synchronized` 只在单 JVM 有效；`outboxRepository.maxSequence(outTradeNo) + 1`（`EventService.java:63`）在并发下会生成重复序号 → `02 §3.6`「去重与乱序」契约失效（消费方按 `sequence` 判序会出错） | 同上；另注：`PaymentOrder.eventSequence` 字段与 `updatePrepay`（`PaymentOrderRepository.java:60-68`）均为死代码，从未被调用 |
| P1-10 | 存储形态与 `01 §2.11` 不一致 | 直接上生产 | H2 文件库 + `ddl-auto: update`（`src/main/resources/application.yml:9,16`）→ 无并发/备份能力、无迁移审计；`01 §2.8` 把「唯一索引」当作幂等基石，而 Hibernate 隐式建的唯一索引在换库时极易漏建（没有 Flyway/Liquibase DDL 文件） | 同上；`backend/src/main` 下无 `db/migration` |
| P1-11 | 无指标端点，`01 §1.6` 的四类看板无从采集 | 上线运维 | `pom.xml` 无 actuator/micrometer（`backend/pom.xml:27-88` 完整依赖清单可证）；「支付成功率/回调失败率/查单补偿次数/对账差异数」只能靠 SQL 手查 | `backend/pom.xml`。**已部分处理（取舍：不引 actuator）**：`common/Metrics` 进程内计数 + `GET /v1/ops/metrics`；告警落库 `alert_record` + `GET /v1/ops/alerts`。四类看板数字均可采集；仍**未做**：Prometheus 导出、JVM/HTTP 指标、渠道耗时直方图（见 §6.1.2） |
| P1-12 | 零自动化测试 | 任何改动 | `backend/src/test` 不存在；`01 §2.5.8` 的契约测试要求、`01 §4.1` 的测试分层、`04/05/06` 三份联调方案里的用例全部没有代码化 → 三个 P0 都是「本来一个并发单测就能拦住」的问题 | 目录不存在。**已部分处理**：`backend/src/test` 已建，12 个集成用例全绿（见 §6.1） |

### 4.3 P2（记录下来，别忘）

| # | 风险 | 证据（甲） |
| --- | --- | --- |
| P2-1 | 差异查询**全量加载后内存过滤分页**：`findByBillDateOrderByCreatedAtDesc(...).stream().filter(...).toList()` 再 `subList` | `domain/service/ReconService.java:289-297` |
| P2-2 | 账单原文落**本地磁盘** `data/statements`，容器重启即失；`01 §2.3` 要求「落对象存储」 | `domain/service/ReconService.java:230-235` |
| P2-3 | `fileUrl` 是**拼接的普通 URL**（`?channel=&billType=`），`urlExpireAt` 写死 1 小时，但**没有真正的签名 URL** → 过期时间字段是安慰剂 | `domain/service/ReconService.java:241-242, 250` |
| P2-4 | MOCK 与 REAL 订单**同表**：`pay_order.channel_mode` 由注册表写入（`PaymentService.java:120, 140`），生产报表/对账若不显式过滤会被 mock 单污染 | `domain/entity/PaymentOrder.java:40-42` |
| P2-5 | 退款重试上限文案「3 次/天」**实际是终身 3 次**：`attemptCount` 只增不减，无日切重置 | `domain/service/RefundService.java:42, 178-180`；`RefundOrderRepository.java:43-49` |
| P2-6 | `01 §2.3` 的 `pay_attempt` 未实现（见 B1） | `domain/entity/` 实体清单 |
| P2-7 | 无路由、无费率快照（见 B10） | `PaymentService.java:124` |
| P2-8 | 分账/结算**不做**——这是 `01 §1.7`、`01 §6.4` 的**明确合规取舍**，不是缺陷。Jeepay 有 `IDivisionService` + `t_pay_order_division_record` + MQ 重试（据源码检索），可在二期评估时直接参考其数据模型；但一期**不应**因此动摇结论 | `docs/01` §1.7、§6.4 |
| P2-9 | 配置注释断链：`application.yml` 让读者去看 `docs/03-environment-checklist-v0.1.md`，该文件**不存在**；且「03」编号已被本报告占用 | `src/main/resources/application.yml:39`（**已修复**：清单顺延为 `docs/08-environment-checklist-v0.1.md`、手册为 `docs/09-real-test-playbook-v0.1.md`，`application.yml` 与 `static/index.html`、`h5.html`、`demo.html` 的引用已同步） |
| P2-10 | 默认值不安全：`event-secret` 默认 `dev-event-secret-change-me`、`api-signature-enabled` 默认 `false`，与 `02 §1.2`「`X-Signature` 必填」不一致 | `application.yml:51, 57` |
| P2-11 | 回调入口未做来源 IP 白名单（`01 §2.7` 第 6 条「仅接受平台来源」） | `api/NotifyApiController.java` 无来源校验；`ApiSecurityFilter.java:40` 显式排除 notify 路径。**已处理**：`api/CallbackGuard`（精确 IP + CIDR 白名单，白名单为空时写 `NOTIFY_IP_WHITELIST_MISSING` 告警而不是静默放行），配置项 `rilapay.security.notify-ip-whitelist`，见 §6.1 |

---

## 5. ④ 明确的设计问题或错误

以下每条都是「我认为这是错的」，不是「建议优化」。

### D1【错误】SPI 的设计承诺与装配实现自相矛盾

- **问题**：`PaymentChannelAdapter` 注释（`:24-25`）与 `01 §2.5.8` 约束（「新增渠道 = 新增一个实现 + 注册，不改网关、不改业务、不改前端」）都承诺「开闭原则」，但 `ChannelRegistry` 用 `channel == WECHAT ? WechatPayAdapter : AlipayAdapter`（`:61-62`）+ `if (channel == WECHAT) … else …`（`:84, 103`）硬编码。**这是文档与代码的双重错误**：文档定了一个代码没有遵守的约束，代码写了一个注释没有兑现的承诺。
- **替代方案**：见 B3。

### D2【错误】SPI 少了 `01 §2.5.8` 定义的两个方法，关单还复用了查询命令

- **问题**：
  1. `01 §2.5.8` 的接口草案有 **`close(CloseCommand cmd)`** 与 **`mapError(String rawCode, String rawMsg)`**。实际代码里 `close` 的入参是 `QueryCommand`（`channel/PaymentChannelAdapter.java:39`），**没有 `CloseCommand`**；`mapError` **不存在**，错误映射分散在各 adapter 内部（如 `channel/wechat/WechatPayAdapter.java:140` 直接 `ChannelError.of(ApiCode.CHANNEL_NOT_OPENED, ...)`）。
  2. 后果不只是「签名不一致」：`QueryCommand` 里没有**关单原因**、没有**部分关单金额**、没有**幂等键**，`PaymentService.close` 只好把 `reason` 留在自己的参数里（`PaymentService.java:204-220`）而无法传给渠道；`PaymentService.create` 里甚至出现了这段占位死代码（甲）：

```java
// domain/service/PaymentService.java:132-133
channelRegistry.runtime(order.getChannel()).mode() == ChannelMode.MOCK
        ? null : null
```

  两个分支都返回 `null`，且这个表达式被塞进了 `PrepayCommand` 的最后一个构造参数。
- **替代方案**：补 `CloseCommand(outTradeNo, channelTradeNo, reason, idempotencyKey)`；把「渠道原始码 → 统一码」收敛为 `mapError`（这样 `01 §2.5.6` 的「适配层必须维护映射表」才有载体，也才能对 `30003` 是否真的被使用做静态检查）；删掉 `:132-133` 死三元。

### D3【错误】回调是「同步处理完再应答」，与 `01 §2.7` 第 1 条的要求相反

- **问题**：`01 §2.7` 流水线是「接收 → 落报文 → 验签 → 解密 → 去重 → 校验 → CAS 迁移 → **立即应答** → 异步业务」，并明确写了「先应答后处理」。代码是：Controller 调 `notifyService.handle(...)`，`handle` 内**同步完成**验签、解密、写库、状态迁移、发事件，全部成功后 Controller 才返回（`api/NotifyApiController.java:30-58` + `domain/service/NotifyService.java:43-85`）。
- **后果**：①应答时延 = 全链路业务时延（含一次 DB 写 + 一次 outbox 写 + 可能有的事件投递），平台侧 5s 超时窗口被业务耗时占用；②与 P0-1 叠加形成「失败即永久丢」——因为「失败要重试」这条路径被同步语义和幂等短路一起堵死了。
- **替代方案**：最小改动版——**保留同步验签与去重**（必须同步，否则无法正确应答），把「状态迁移 + 业务」改为**先落 `PENDING` 记录并应答成功，再由本地任务/队列消费**；同时把去重条件改成「仅 `PROCESSED/IGNORED` 才短路」（见 D4）。这样 `01 §2.7` 的「异步业务」和 `P0-1` 的修复是同一件事。

### D4【错误】幂等的判定键不等于幂等的判定语义

- **问题**：`NotifyService` 用 `existsByDedupeKey(dedupeKey)` 判重（`NotifyService.java:57`），把「这条事件我见过」当成「这条事件我处理成功了」。这是两个不同命题。同时对外 API 的 `Idempotency-Key`（`02 §1.2` 定义、`ApiSecurityFilter.java:72-79` 读取）只做了「同键不同 body 报错」，没有做「同键返回首次结果」。
- **替代方案**：
  1. 回调侧：`exists` 改为「查状态」——`PROCESSED`/`IGNORED` 才短路；`FAILED`/`PENDING` 允许重入并 `attempts + 1`，超过阈值落 `DEAD` 并告警（这就是 `05/06` 联调方案里可以真测的路径）。
  2. 对外侧：要么按 `02 §1.2` 真正实现「同键返回首次结果」（需持久化 `Idempotency-Key → response` 24h），要么把 `02 §1.2` 的措辞降级为当前实现，**不要留半实现**。

### D5【错误】运行环境状态被写进了交易事实表

- **问题**：`channelMode`（`MOCK`/`REAL`）写在 `pay_order` 上（`PaymentOrder.java:40-42`），由注册表在运行时决定并落库（`PaymentService.java:120, 140`）。`01 §2.3` 的 `pay_order` 字段清单里没有这个字段。
- **后果**：历史订单的 `channelMode` 记录的是「下单那一刻」的渠道模式，这本身是合理的；但因为它与「金额/状态/渠道」同表同权重，任何报表/对账 SQL 只要忘了 `where channel_mode='REAL'`，就会把 mock 流水算进经营数据。`ReconService` 也**没有**按 `channelMode` 过滤（`ReconService.java:146-148` 只按 `paidAt` 与 `channel` 过滤）。
- **替代方案**：生产 profile 下禁止 `MOCK`（启动 fail-fast）；或把 mock 流水写独立 schema/表；至少要在对账与报表层强制过滤，并把这条写进 `01 §2.3` 的字段说明。

### D6【错误】「3 次/天」的重试策略没有日切

- **问题**：`MAX_RETRY_PER_DAY = 3`、判断 `attemptCount >= MAX_RETRY_PER_DAY`（`RefundService.java:42, 178-180`），但 `attemptCount` 由 `casAttempt` 单调自增且**没有任何按日重置逻辑**。`01 §2.5.7` P7 行写的是「最多 3 次/天」。
- **后果**：一个退款单在 Day 1 用完 3 次后，Day 2 起永久不可重试——与文档承诺相反，且会把本可自愈的退款逼到人工。
- **替代方案**：改成「滑动窗口」——按 `last_attempt_at` 判断 `count(attempts in last 24h) < 3`（需要 attempt 明细表，正好与 B1 的 `pay_attempt` 同一波做），或直接改文档为「同一退款单最多重试 3 次，之后转人工」。

### D7【错误】`PaymentStatus` 里维护了一张没人用的状态迁移表

- 见 P1-2。这里单独列出是因为它属于「**看起来有治理、实际没有治理**」的典型：评审者看到 `ALLOWED` 会以为迁移已被统一校验，从而放过真正的风险点。要么让它成为唯一校验入口，要么删掉它。

---

## 6. ⑤ 修改建议清单

优先级：P0 = 本期必修；P1 = 本期收尾前；P2 = 下期/记录在案。

| 优先级 | 建议 | 文档落点 | 代码落点 |
| --- | --- | --- | --- |
| **P0-1** | 回调去重改为「按处理状态短路」：`PROCESSED/IGNORED` 才返回成功；`FAILED` 允许重入并计数，超阈值置 `DEAD` + 告警 | `01 §2.7` 第 2/4 条；`02 §3.6` | `domain/service/NotifyService.java:56-60`；`domain/repository/NotifyEventRecordRepository.java:10` |
| **P0-1b** | 增加**退款补偿任务**：扫 `PROCESSING` 超时退款单调 `queryRefund` 纠偏（与支付补偿对称） | `01 §2.7` 第 4 条；`01 §1.4` 主动补偿行 | 新增 `RefundCompensationJob`；`domain/service/RefundService.java:152-168` 已有 `query(refresh=true)` 可复用 |
| **P0-2** | 下单捕获唯一约束冲突 → 回读既有单 → 返回首次结果 | `01 §2.8` 第 1 行 | `domain/service/PaymentService.java:101-122` |
| **P0-3** | 退款累计校验改为 CAS UPDATE 或行锁 / 订单维度分布式锁 | `01 §1.4` 退款行；`01 §2.8` 并发控制行 | `domain/service/RefundService.java:86-106`；`PaymentOrderRepository` 新增 CAS 累加方法 |
| P1-1 | ~~让 `REFUND_FAIL` 可达~~ → **改为删除**（既然一期不区分「退款失败单」状态，保留不可达枚举只会制造死分支；已同步改 `01/02/09` 的状态字典） | `01 §1.5`、`01 §2.5.5` | `domain/enums/PaymentStatus.java`（删除 `REFUND_FAIL` 及两处调用点） |
| P1-2 | ~~状态迁移表要么成为唯一校验入口，要么删除~~ → **已删除**：迁移约束只由各 `casXxx` 的 `where status in (...)` 表达，不再维护第二份无人调用的表 | `01 §1.5` 迁移约束表 | `domain/enums/PaymentStatus.java`（删除 `ALLOWED` 与 `canTransitionTo`） |
| P1-3 | 新增「处理差异」写接口（`AUTO_FIXED/MANUAL_FIXED/IGNORED` + 备注 + 操作人） | `01 §2.9` 处理流程；`02 §2.12` | `api/ReconApiController.java`；`domain/service/ReconService.java` |
| P1-4 | 退款逐笔比对；如需新增差异类型（如 `REFUND_ONLY`），**必须同时**改 `01 §2.9` 与 `02 §1.9` 的枚举字典，禁止单边引入 | `01 §2.9` 比对维度与五类差异；`02 §1.9` | `domain/service/ReconService.java:161-192`；`domain/enums/DiffType.java` |
| P1-5 | 实现限流（`40003` + `Retry-After`）与渠道熔断；增加 `pay_switch(channel, scene, enabled)` 与 L0~L3 降级的显式出口 | `01 §2.5.7` 限流与熔断段；`01 §1.6` 可运维行 | `api/ApiSecurityFilter` 或新增 `RateLimitFilter`；`config/ChannelRegistry` |
| P1-6 | 清理未使用错误码，或补齐其抛出点（`40002`/`40003`/`50003`；`30003` 需确认） | `01 §2.5.6`；`02 §1.8` | `common/ApiCode.java` |
| P1-7 | nonce 与幂等键落 Redis/DB（TTL 300s），去掉「超 1 万条整体清空」 | `01 §2.10` 防重放行；`02 §1.2` | `api/ApiSecurityFilter.java:30-31, 123-130` |
| P1-8 | 定时任务加分布式互斥（ShedLock 或 DB 租约） | `01 §2.11` 任务调度行 | `domain/service/CompensationJob.java:24`；`domain/service/EventService.java:104` |
| P1-9 | 事件 `sequence` 改由 DB 序列生成（outbox 自增或按单号分片序列） | `02 §3.3` 报文字段；`02 §3.6` | `domain/service/EventService.java:54, 63` |
| P1-10 | 生产切 MySQL 8 + Flyway 显式 DDL（含全部唯一索引），`ddl-auto` 改 `validate` | `01 §2.11` 数据库行；`01 §2.8` | `src/main/resources/application.yml`；新增 `db/migration/V1__init.sql` |
| P1-11 | 接入 actuator + micrometer，暴露四类业务指标 | `01 §1.6` 可观测行 | `backend/pom.xml` |
| P1-12 | 建 `backend/src/test`，以 `MockPlatform` 为基座写「渠道契约测试」，先覆盖三个 P0 的并发/重试用例（**已部分完成**：`PaymentFlowIntegrationTest` 现有 12 个用例，含 5 个新增 P0 回归；渠道契约矩阵仍未做） | `01 §2.5.8` 约束第 3 条；`01 §4.1` | `backend/src/test/java/com/graddu/rilapay/PaymentFlowIntegrationTest.java` |
| P2-1 | 差异查询改 keyset 分页 | `02 §1.4` 分页规范 | `domain/service/ReconService.java:289-297` |
| P2-2 | 账单落对象存储 + 真正的签名 URL（有效期与 `urlExpireAt` 一致） | `01 §2.3` `recon_file`；`01 §2.9` 账单获取 | `domain/service/ReconService.java:230-250` |
| P2-3 | 实现 `pay_attempt`（建议同时解决 B1/D6/P1-9 的归因问题） | `01 §2.3` `pay_attempt` | `domain/entity` 新增；`PaymentService`/`RefundService` 写入 |
| P2-4 | 生产 profile 禁止 MOCK（fail-fast），或对账/报表强制过滤 `channel_mode` | `01 §2.3` `pay_order` 字段说明 | `config/ChannelRegistry.java:47-76`；`ReconService.java:146-148` |
| P2-5 | `pay_order` 预留 `route_algorithm`/`fee_rate` 快照字段 | `01 §2.5` P1；`02 §2.1` | `domain/entity/PaymentOrder.java`；`PaymentService.create` |
| P2-6 | 修正 `application.yml` 断链注释；环境清单另编号（建议 08），不要占用 `03` | — | `src/main/resources/application.yml:39` |
| P2-7 | 默认值安全化：`event-secret` 无默认值（启动即校验）、`api-signature-enabled` 生产默认开 | `01 §2.10`；`02 §1.2` | `application.yml:51, 57` |
| P2-8 | 回调入口加来源 IP 白名单 | `01 §2.7` 第 6 条 | `api/NotifyApiController.java` |
| P2-9 | 清理死代码：`PaymentStatus.canTransitionTo`（或改造）、`PaymentOrder.eventSequence`、`PaymentOrderRepository.casStatus/updatePrepay`、`PaymentService.java:132-133` | — | 见 D2/D7 |
| P2-10 | 在 `01 §1.7` 明确「不做分账/结算」为**合规取舍**，并把 Jeepay 的 `IDivisionService` 列为二期评估项 | `01 §1.7`、`01 §6.4` | — |

### 6.1 本轮修复状态（2026-12-12，代码基线：`e:\rilapay` 工作区；该目录**不是 git 仓库**，故以「文件 + 方法名」标注位置）

验证方式：`cd backend && mvn -B test` → `Tests run: 25, Failures: 0, Errors: 0, Skipped: 0`（`PaymentFlowIntegrationTest` 18 + `SecurityGuardTest` 7，连续两次运行均通过）。

| 项 | 状态 | 代码位置 | 回归测试（`PaymentFlowIntegrationTest`） |
| --- | --- | --- | --- |
| P0-1 | **已修复** | `domain/service/NotifyService.java`（`handle`/`claim`/`markDead`）、`domain/entity/NotifyEventRecord.java`（`attempts`）、`domain/repository/NotifyEventRecordRepository.java`（`findByDedupeKey`/`incrementAttempts`） | `failedCallbackIsReprocessedOnRedelivery`、`repeatedFailedCallbackGoesDeadAfterMaxAttempts` |
| P0-1b | **已修复** | 新增 `domain/service/RefundCompensationJob.java`；`domain/service/RefundService.java`（`compensate`/`pendingForCompensation`）、`domain/repository/RefundOrderRepository.java`（`findByStatusInAndCreatedAtBefore`）、`config/RilapayProperties.java`（`refundTimeoutSeconds`） | `stuckProcessingRefundIsReconciledByCompensation` |
| P0-2 | **已修复** | `domain/service/PaymentService.java`（`create`/`insertOrder`/`resumeOrPrepay`/`lockOf`） | `concurrentSameTradeNoCreatesSingleOrder` |
| P0-3 | **已修复** | `domain/repository/PaymentOrderRepository.java`（`reserveRefundAmount`）、`domain/service/RefundService.java`（`create`）、`domain/repository/RefundOrderRepository.java`（`casStatus`，避免「回调比渠道响应先到」时状态被覆盖） | `concurrentRefundsCannotExceedPaidAmount` |
| P1-1 | **已按「清理」处理**（改为删除，不做可达化） | `domain/enums/PaymentStatus.java`；调用点 `PaymentService.java`；同步 `01 §1.5`/`§2.5.5`、`02 §1.9`/`§6`、`09 §3.9`、`static/h5.html`/`pc.html`、`apps/*` | 由既有状态机用例覆盖 |
| P1-2 | **已按「清理」处理**（删除死迁移表） | `domain/enums/PaymentStatus.java` | 同上 |
| P2-9（部分） | **已修复**：`PaymentService` 的 `? null : null` 死三元已删除（`PrepayCommand` 的 `notifyUrl` 直接传 `null`）；`PaymentStatus.canTransitionTo` 已删除。**未做**：`PaymentOrder.eventSequence` 与 `casStatus`/`updatePrepay` 仍是死代码 | `domain/service/PaymentService.java` | — |
| P1-12 | **部分完成**：`backend/src/test` 已建，18 个集成用例 + 7 个安全单测全绿；渠道契约矩阵仍未做 | `backend/src/test/java/com/graddu/rilapay/PaymentFlowIntegrationTest.java`、`SecurityGuardTest.java` | 全部 25 个 |

### 6.2 第二轮：资金安全与稳定性加固状态（2026-12-12）

范围约束：只做「资金一致性 / 防盗刷 / 稳定性」，不新增业务场景、不删既有功能；**未改动 `01`/`02` 已定接口字段**（新增内容见 §6.2.1）。

| 项 | 状态 | 代码位置 | 测试 |
| --- | --- | --- | --- |
| 金额 + 币种一致性（下单/预支付/回调/退款/对账五处） | **已修复** | `domain/service/PaymentService.java`（`validate`/`resumeOrPrepay`/`applyPaymentNotify`/`applyQueryResult`）、`domain/service/RefundService.java`（`create`/`applyRefundNotify`/`applyRefundQuery`）、`domain/service/ReconService.java`（非 CNY 订单告警 + 金额比对）、`channel/model/NotifyResult.java`（新增 `currency`，适配层从 `amount.currency` 取值） | `currencyMismatchCallbackIsRejected`、`amountMismatchCallbackIsRejected` |
| 差异/异常**落库告警**（不再只打日志） | **已修复** | 新增 `domain/entity/AlertRecord.java`、`domain/repository/AlertRecordRepository.java`、`domain/service/AlertService.java`（`REQUIRES_NEW` 独立事务，保证「业务回滚也留痕」）、`api/OpsApiController.java`（`GET /v1/ops/alerts`） | `currencyMismatchCallbackIsRejected`、`closeIsRefusedWhenChannelAlreadyPaid`、`crossCallerQueryIsRejected`、`reconFindsChannelOnlyDifference` |
| 回调验签强制 | **已具备（本轮补说明）**：三个适配器（含 MOCK）在 `parseNotify` 内**无条件**验签，失败抛 `30002` 且不落业务，不存在关闭开关 | `channel/wechat/WechatPayAdapter.java`、`channel/alipay/AlipayAdapter.java`、`channel/mock/MockChannelAdapter.java` | `forgedCallbackIsRejected` |
| 回调来源 IP 白名单（P2-11） | **已修复** | `api/CallbackGuard.java`（精确 IP + CIDR；白名单为空时 `alertOnce` 写 `NOTIFY_IP_WHITELIST_MISSING`，不静默放行）、`api/NotifyApiController.java`、`config/SecurityStartupCheck.java`（启动自检） | `SecurityGuardTest#callbackGuardAcceptsExactAndCidrWhitelistEntries`、`#callbackGuardRejectsIpOutsideWhitelist`、`#callbackGuardDoesNotSilentlyPassWhenWhitelistMissing` |
| 防重放 nonce + 幂等键**落库**（P1-7） | **已修复** | `api/ApiSecurityFilter.java`（`claimNonce`/`checkIdempotency`）、新增 `domain/entity/ApiNonceRecord.java`、`domain/entity/IdempotencyRecord.java` + 两个 Repository、`domain/service/SecurityRecordCleanupJob.java`（TTL 清理） | `replayedNonceIsRejected`、`idempotencyKeyReusedWithDifferentBodyIsRejected` |
| 订单归属校验（防越权） | **已修复（在既有字段内）** | `domain/service/OrderAccessGuard.java`；接入 `PaymentService.query/close/sync`、`RefundService.create/query/retry`；归属标识用 02 §1.2 已有的可选头 `X-App-Id` + 订单 `appId` 字段，不新增对外字段 | `crossCallerQueryIsRejected` |
| 关单前必须向渠道确认 | **已修复** | `domain/service/PaymentService.java`（`close`：先 `query`，已支付则用**独立事务**纠正状态并返回 `20004`；查单失败拒绝关单；未产生渠道单的 `INIT` 订单不再调用渠道关单） | `closeIsRefusedWhenChannelAlreadyPaid`、`paidAfterCloseProducesAbnormalAndKeepsClosed` |
| 限流（单 IP 30 QPS / 单调用方 5 QPS，`40003`+`Retry-After`） | **已修复** | `api/RateLimitFilter.java`、`common/QpsLimiter.java`、`common/ClientIp.java`；配置 `rilapay.limit.*` | `SecurityGuardTest#rateLimitFilterReturns429WithRetryAfter`、`#qpsLimiterRejectsBeyondThresholdWithinOneSecond` |
| 异常金额 / 短时多笔下单告警 | **已修复（只告警不拦截）** | `domain/service/PaymentService.java`（`riskScan`）、`domain/repository/PaymentOrderRepository.java`（`countByClientIpAndCreatedAtAfter`）；阈值 `rilapay.limit.large-amount-threshold`、`burst-*` | 由 `riskScan` 日志与 `/v1/ops/alerts` 可查；未做自动化断言（阈值型告警，断言成本高，见 §6.2.2） |
| 渠道熔断 | **已修复** | `config/ChannelCircuitBreaker.java`、`channel/GuardedChannelAdapter.java`、`config/ChannelRegistry.java`（出站调用统一包熔断，入站回调不熔断） | 未做自动化断言（需注入渠道故障），熔断打开计入 `channel.circuit_open` 指标 |
| 对账差异告警 + 退款逐笔比对（P1-4） | **已修复** | `domain/service/ReconService.java`（`refundDiff`/`mergeRefundDetails`/差异告警）、`domain/service/BillParser.java`（`BillRecord.refundDetails`） | `reconFindsChannelOnlyDifference`（含 `RECON_DIFF` 告警断言） |
| 每日账务平衡校验（每天为每个渠道对 T-1 账单对账） | **已修复** | `domain/service/ReconDailyJob.java`（cron `rilapay.recon.daily-cron`，默认 02:30 Asia/Shanghai） | `dailyReconJobCreatesTaskForYesterday` |
| 可观测指标（P1-11，自建替代 actuator） | **已部分修复** | `common/Metrics.java`、`api/OpsApiController.java`（`GET /v1/ops/metrics`）；支付/退款/回调/对账/限流/熔断/告警 12 类计数 | `replayedNonceIsRejected` 间接覆盖；指标本身未做断言 |

#### 6.2.1 本轮新增的对外可见变化（未改既有字段，必须知会调用方）

1. **新增两个只读运维接口**：`GET /v1/ops/alerts?limit=` 与 `GET /v1/ops/metrics`。只返回告警/计数，不含内部主键；仍需 `X-Timestamp`/`X-Nonce`（走同一验签过滤器），但不参与限流。02 文档的 P1~P14 字段**一个都没动**。
2. **`X-App-Id` 从「可选、无行为」升级为「可选、有行为」**：带该头访问订单相关接口时会校验订单归属（订单未绑定则首次绑定），不一致返回 `40001` 并落告警。不带该头时行为与以前完全一致（保证 02 契约兼容）。
3. **关单语义收紧**：`POST /v1/payments/{outTradeNo}/close` 现在会先向渠道查单；渠道已支付返回 `20004 ORDER_PAID`（并把本地状态纠正为 `PAID`），渠道查单失败则拒绝关单（`30003`/`30001`），不再「先关渠道再改本地」。未生成渠道单的 `INIT` 订单直接本地关单，不调用渠道。
4. **限流真实生效**：超限返回 HTTP 429 + `40003` + `Retry-After`（02 §1.6 已约定，此前从未触发）。
5. **回调来源 IP 不在白名单会被拒绝**（`40001`）。白名单为空时不拦截，但会写告警并在启动自检中提示——这是刻意的取舍：mock 联调没有固定出口 IP，硬拒绝会让回调链路整体不可用。
6. **关键路径超时/重试/熔断的当前预算（已落地）**：渠道建连 5s（`WechatPayAdapter`/`AlipayAdapter` 的 `HttpClient.connectTimeout`）；微信 SDK 单次调用沿用 SDK 默认读超时；账单下载 60s；渠道连续失败 5 次 → 熔断 30s（期间直接 `50002`）；回调处理失败重投，`attempts > 5` 置 `DEAD`；事件推送 `maxAttempts=8` + 退避表；限流 30 QPS/IP、5 QPS/调用方。**未做**：把每个接口的超时预算做成配置项（当前是常量）。

#### 6.2.2 本轮**未**处理（仍在清单里）

- **`pay_switch(channel, scene, enabled)` 止损开关与 L0~L3 降级编排**（P1-5 剩余部分）。
- **`40002 RISK_REJECTED`、`50003 PROCESSING` 仍未抛出**：一期不做「风控拒绝」与「异步处理中」语义，保留枚举以免改字典（P1-6 剩余部分）。
- **分布式互斥（P1-8）、outbox `sequence` DB 序列（P1-9）、MySQL+Flyway（P1-10）**。
- **actuator/Prometheus 导出、渠道耗时直方图**（P1-11 剩余部分）；多实例下 `Metrics` 与限流、熔断计数均按实例独立统计。
- **对账差异的写接口（P1-3）**：本轮只做到「差异落库 + 告警」，`AUTO_FIXED/MANUAL_FIXED/IGNORED` 的写入口仍未实现。
- **异常金额/高频下单与熔断的自动化断言**：需要可控的故障注入与时间控制，本轮只在代码与指标层落地。
- **按设备维度限流**：02 没有设备标识字段，做设备级限流必须新增请求头（如 `X-Device-Id`），属契约变更，本轮只做 IP + 调用方两个维度。
- **超时预算配置化**：渠道建连/读超时、账单下载超时目前是适配器内常量，未做成 `rilapay.channel.timeout-*` 配置项。
- **`X-App-Id` 强制化**：要变成必填并为每个接入方签发凭据，属于 02 契约变更，需单独评审。

#### 6.2.3 签名与鉴权现状（明确取舍，不留模糊）

- **客户端不持有签名私钥**：这是硬约束。02 §1.7 要求调用方用私钥签 `X-Signature`，但三端（小程序 / Android / H5）都不可能安全保存私钥，因此本项目只有两条合法路径：①**服务端关闭调用方验签**（`RILAPAY_API_SIGNATURE_ENABLED=false`，靠 `X-Timestamp` + `X-Nonce` 落库防重放兜底，仅限联调）；②**代签服务**（私钥只在服务端，端侧向代签服务换取签名，生产推荐）。**设备鉴权未实现**：没有设备证书/设备指纹体系，`X-App-Id` 只是「归属标识」而非身份认证，不能当鉴权用。
- **回调方向相反且更强**：平台 → 网关的回调是**无条件验签**（微信 APIv3 平台证书/公钥、支付宝 RSA2、mock HMAC），验签失败直接 `30002` 且不落业务；本轮又加了来源 IP 白名单作为第二道闸。

#### 6.2.4 第一轮修复顺带改变的行为（需要知会调用方）

1. **退款单「先落库再调渠道」**：`RefundService.create` 不再用一个大事务包住渠道调用，退款单先提交（`APPLIED`）再调渠道，避免「退款成功回调比渠道响应先到 → 本地查不到退款单 → 回调 400 丢失」。因此渠道调用抛错时退款单会保留为 `FAIL`（可走 `/v1/refunds/{outRefundNo}/retry`），而不是像以前一样整行回滚消失。
2. **退款累计额随状态变化实时重算**：退款进入 `PROCESSING`/成功/失败都会调用 `recalculateOrder`，`pay_order.refunded_amount` 始终等于「`PROCESSING` + `SUCCESS` 退款额之和」，失败金额自动释放预占。
3. **下单不再整体事务**：`PaymentService.create` 先提交订单行再调渠道，渠道失败时订单保留为 `INIT`（下次同号请求会复用并重试预支付），不会像以前一样整行回滚。
4. **`REFUND_FAIL` 从对外状态字典移除**：`01`/`02`/`09` 与前端页面、小程序、Android demo 已同步；退款失败请以退款单 `status=FAIL`（`GET /v1/refunds/{outRefundNo}`）判断。

#### 6.2.5 第一轮未处理项（仍在清单里）

P1-3（对账差异闭环写接口）、P1-8（分布式互斥）、P1-9（事件 `sequence`）、P1-10（MySQL+Flyway）与全部 P2 项；P0 修复里的「进程内分片锁」只保证单实例不重复预支付，多实例仍需 Redis/DB 分布式锁（与 P1-8 同源）。第二轮已处理的 P1-4/P1-5（限流熔断）/P1-7/P1-11（自建指标）/P2-11 见 §6.2。

---

## 7. 附录 A：术语与枚举一致性核对（防止本文引入第三套说法）

本文只使用 `01`/`02` 已定义的术语，核对结论如下：

| 类别 | 取值（本文与 01/02 一致） | 是否新增 |
| --- | --- | --- |
| 支付状态 | `INIT` `PAYING` `PAID` `CLOSED` `REFUNDING` `REFUNDED`（`01 §1.5`、`01 §2.5.5`、`02 §1.9`、`PaymentStatus.java` 完全一致；`REFUND_FAIL` 已按 P1-1 删除） | 否 |
| 退款状态 | `APPLIED` `PROCESSING` `SUCCESS` `FAIL` `CLOSED`（`01 §2.5.5`、`02 §1.9`、`RefundStatus.java` 一致） | 否 |
| 渠道 | `WECHAT` `ALIPAY`（`01 §2.5.5`、`Channel.java` 一致；`MOCK` 只是实现模式，不是渠道值，见 `ChannelMode`） | 否 |
| 场景 | `APP` `H5` `JSAPI` `MINI_PROGRAM` `NATIVE`（`01 §1.3`、`02 §1.9`、`Scene.java` 一致） | 否 |
| 错误码 | 24 个 + `0`，语义与 `01 §2.5.6` 表格逐条一致（`ApiCode.java` 可对表） | 否 |
| 对账差异 | `LOCAL_ONLY` `CHANNEL_ONLY` `AMOUNT_MISMATCH` `REFUND_MISMATCH` `STATUS_MISMATCH`（`01 §2.9` 五类、`02 §1.9`、`DiffType.java` 一致） | 否 |
| 差异处理 | `PENDING` `AUTO_FIXED` `MANUAL_FIXED` `IGNORED`（`02 §1.9`、`HandleStatus.java` 一致） | 否 |
| 数据模型 | `pay_attempt` 一词来自 `01 §2.3`，本文未自造 | 否 |
| 事件 | `eventId` / `eventVersion` / `sequence` / `eventType`（`02 §3.3`、`EventService.java:66-72` 一致） | 否 |

唯一的**潜在**新增是 B/P1-4 提到的 `REFUND_ONLY` 差异类型：本文的主张是「若确需新增，必须同步修改 `01 §2.9` 与 `02 §1.9` 的枚举字典并升版」，而不是在代码里先加。

---

## 8. 附录 B：待验证清单（不在本次结论强度内）

| # | 待验证项 | 为什么没定论 | 建议验证方式 |
| --- | --- | --- | --- |
| V1 | `30003 CHANNEL_TIMEOUT` 是否真的会被抛出 | 适配层是否在超时路径上包 `ChannelError.of(ApiCode.CHANNEL_TIMEOUT, ...)`，本次未逐个 adapter 全文核对 | 全仓检索 `CHANNEL_TIMEOUT`；或写一个超时 mock 用例 |
| V2 | Hyperswitch 的「对账」是否只有商业版 | 全仓检索 `Reconciliation` 只命中个别 connector transformer，README 宣传语无源码佐证（丙） | 读商业版文档 / 提 issue 确认 |
| V3 | Medusa v2 的 payment provider 现状 | GitHub 主仓 `pushed_at` 2023-11-23，v2 代码可能在别的仓库；本文只引用其历史设计 | 查 medusajs 组织下的其它仓库 |
| V4 | Jeepay 是否有对账模块 | 「开源版无对账」来自全仓 grep + README 把结算/对账列为商业服务（乙） | 直接看其商业版功能列表或 issue |
| V5 | `01 §6.11`「统一接口 ≠ 统一能力」在代码中的落地程度 | `CapabilityService` 已返回 `reasonCode`/`requiresFields`，但各 adapter 的 `capability()` 声明是否与真机权限一致，需真机验证 | 按 `07-demo-runbook` 用真实商户号跑 P14 对照 |
| V6 | 微信/支付宝官方重投策略细节（次数/窗口） | 官方规则会变，`01 §2.7` 已标注「以官方为准」 | 上线前复核官方文档 |
| V7 | LGPL-3.0（Jeepay）对本项目的合规影响 | 本文只做架构对标，不引用其代码；若将来直接复用其代码需法务评估 | 法务 + 许可证扫描 |

---

## 9. 一句话结论

1. **架构方向是对的**：统一 SPI（10 个抽象方法 + 1 个默认方法）+ 统一金额单位 + CAS 状态迁移 + Outbox 事件 + 5 类对账差异，这五项与 Hyperswitch / Sylius / Kill Bill 的公开设计同源，且在对账与能力查询上**领先于中国阵营唯一可对标的 Jeepay**（Jeepay 开源版无对账、无 mock，早期认为的幂等竞态已由 `docs/22` 修正）。
2. **真正的差距不在「功能少」，而在「承诺没兑现」**：`01 §2.5.7` 的限流/熔断/降级、`01 §2.5.8` 的契约测试与 `mapError`、`01 §2.7` 的先应答后处理、`01 §2.8` 的重复提交返回同一单、`01 §2.9` 的差异闭环——这五条文档都写了，代码都没做或只做了一半。
3. **三个 P0 都是并发/重试类缺陷，且都能用一个契约测试拦住**：回调重投被幂等短路（退款永久卡 `PROCESSING`）、下单并发撞唯一键返 500、退款并发超退。优先级高于任何新功能（含 `pay_attempt`、路由、指标）。

---

## 10. 变更记录

| 版本 | 日期 | 内容 |
| --- | --- | --- |
| v0.1 | 2026-12-12 | 首版：11 个开源项目对标（元数据全部实抓并二次复核）、13 个维度逐项对照、3 个 P0 + 12 个 P1 + 11 个 P2、7 个设计错误、10 条借鉴设计、修改建议表 |
