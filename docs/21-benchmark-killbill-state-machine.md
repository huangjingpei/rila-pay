# 21 · Kill Bill 状态机外置机制精读与本项目对照

> 标杆步骤 4（承接 `18-benchmark-payment-gateway.md`、`19-benchmark-daxpay.md`、`20-benchmark-summary-and-action-list.md`）。
> 精读对象：[killbill/killbill](https://github.com/killbill/killbill)（Apache-2.0，5,886★，2026-12-11 仍有 push）。
> 聚焦主题：**支付状态机外置为 XML + 可导出 DOT 图做测试**——这是前 3 步都没触及的维度。
> 源码获取：`git clone --depth 1 --filter=blob:none --sparse`，仅拉 payment 模块（约 2MB，未拉全仓 683MB）。
> 本文所有结论均基于实际源码，标注文件路径；与 `03-open-source-payment-benchmark-review-v0.1.md` §B2 的摘要互为印证（本文是逐层精读版）。

---

## 1. 为什么选 Kill Bill 作为第 4 个对象

前三步看清了三件事：`payment-gateway` 教会我们 SPI 与幂等的底线，`DaxPay` 教会我们生产 fail-fast 与沙箱分态，`docs/20` 收敛出唯一必做项。但三者都是「状态机写在代码里」这一流派——**状态迁移规则藏在 enum 和 CAS 的 `where` 子句里，人读代码才能拼出全貌**。

Kill Bill 是另一个流派的代表：**把状态机整张表外置成 XML，运行时加载，测试时导出成 DOT 图**。这正好补上我们文档体系里「状态机如何被验证、被评审、被租户定制」这一空白。它不是要我们照搬（我们体量远小于它），而是要回答一个问题：**当状态机变复杂时，业界怎么防止它变成没人看得懂的意大利面？**

---

## 2. Kill Bill 状态机机制（源码级拆解）

### 2.1 全貌：8 套状态机 + 4 维操作结果

`payment/src/main/resources/org/killbill/billing/payment/PaymentStates.xml`（498 行）定义了 8 套独立状态机：

```
BIG_BANG / AUTHORIZE / CAPTURE / PURCHASE / REFUND / CREDIT / VOID / CHARGEBACK
```

每套状态机的状态都遵循同一模板（以 REFUND 为例，共 5 态）：

```
REFUND_INIT ──成功──> REFUND_SUCCESS
     ├──失败──> REFUND_FAILED
     ├──异常──> REFUND_ERRORED
     └──挂起──> REFUND_PENDING ──成功/失败/异常──> REFUND_SUCCESS/FAILED/ERRORED
```

转移的核心公式是**四元组**：

```
(初始状态, 操作 operation, 操作结果 operationResult) → 终态
```

其中 `operationResult` 只有 4 个取值（源码 `<operationResult>` 精确提取）：

| operationResult | 语义 | 落到的状态后缀 |
|---|---|---|
| `SUCCESS` | 渠道明确成功 | `_SUCCESS` |
| `FAILURE` | 渠道明确拒绝（如余额不足） | `_FAILED` |
| `PENDING` | 渠道受理但未终局（异步通知待回） | `_PENDING` |
| `EXCEPTION` | 系统/渠道异常，结果未知 | `_ERRORED` |

**这里有一个精细设计值得单独记**：`FAILURE` 和 `EXCEPTION` 被刻意分开。前者是「业务失败的终态」，后者是「系统异常的终态」——语义不同，后续动作不同（失败可提示用户换卡，异常要进补偿）。我们项目目前把两者都归进 `CLOSED`/`FAIL`，损失了这个区分（详见 §4）。

### 2.2 状态机怎么被驱动：Helper + 两组 Callback

**加载层**——`PaymentStateMachineHelper.java` 注释写得很直白：

```java
// This class needs to know about the payment state machine xml file.
// All the knowledge about the xml file is encapsulated here.
private final StateMachineConfigCache stateMachineConfigCache;
```

- `PaymentStateMachineHelper` 是**唯一知道 XML 细节的类**，对外只暴露 `getInitStateForTransaction()` / `getSuccessfulStateForTransaction(type)` / `getPendingStateForTransaction(type)` / `getErroredStateForTransaction(type)` 这类语义方法，调用方不碰状态名字符串。
- 它还维护了 `STATE_NAMES`（28 个状态常量，7 类交易 × 4 态）供索引/查询用。
- `StateMachineConfigCache` 是配置的缓存层，`03` 文档指出它支持**租户级覆盖**（tenant override），即不同租户可挂不同状态机配置。

**执行层**——状态进入/离开时挂两类回调（`core/sm/payments/`）：

| Callback | 触发时机 | 做什么 |
|---|---|---|
| `PaymentLeavingStateCallback.leavingState()` | 离开旧状态 | 创建新支付事务（`createNewPaymentTransaction()`），**但 PENDING 的 completion 除外**——注释明确说明 PENDING 时不新建事务，留给异步完成 |
| `PaymentEnteringStateCallback.enteringState()` | 进入新状态 | 把插件返回的 `PaymentInfoPlugin` 转成 `TransactionStatus`，`daoHelper.processPaymentInfoPlugin(...)` 落库；若事务未创建则发 `DefaultPaymentErrorEvent` 事件 |

状态持久化与事件发布被封装在 `daoHelper.processPaymentInfoPlugin` 里——**进状态即落库+发事件**，这一点和我们的 `casPaid` 成功后写 Outbox 事件是同构思路。

### 2.3 PENDING 的异步完成：*Completed 类族 + janitor 补偿

每个交易类型都有对应的 `*Completed` 类：

```
AuthorizeCompleted / CaptureCompleted / PurchaseCompleted /
RefundCompleted / CreditCompleted / VoidCompleted / ChargebackCompleted
```

它们全部继承 `PaymentEnteringStateCallback`，是**空壳类**——真正的「PENDING→SUCCESS/FAILED」推进由框架在异步通知到达时把 operationResult 喂回状态机完成。

配套的补偿机制在 `core/janitor/`：

- `IncompletePaymentTransactionTask`：`TRANSACTION_STATUSES_TO_CONSIDER = [PENDING, UNKNOWN]`，扫描卡在这两个状态的交易，拿最新插件信息纠正状态；带 `GlobalLocker` 账号级锁防并发；注释写明「Invoked on-the-fly or as part of the Janitor notification queue」。
- `IncompletePaymentAttemptTask`：走 control API 的支付补偿（另一条路径）。

**这和我们项目的 `CompensationJob`（扫超时 PAYING）+ `RefundCompensationJob`（扫超时 PROCESSING）是同一个套路**，区别只是它们用 PENDING/UNKNOWN 两个状态 + 账号锁，我们用 `where status in` CAS + 时间阈值。

### 2.4 杀手锏：导出 DOT 图做测试/评审

`payment/src/test/java/org/killbill/billing/payment/TestDefaultStateMachineConfigDOTGenerator.java` 全文只有一个测试：

```java
@Test(groups = "fast")
public void testStateMachine() throws Exception {
    final DefaultStateMachineConfig sms = XMLLoader.getObjectFromString(
        Resources.getResource("org/killbill/billing/payment/PaymentStates.xml").toExternalForm(),
        DefaultStateMachineConfig.class);
    final DefaultStateMachineConfigDOTGenerator generator = new DefaultStateMachineConfigDOTGenerator("Payment", sms);
    generator.build();
    System.out.println(generator.toString());
    // Files.write((new File("/var/tmp/PaymentStates.dot")).toPath(), generator.toString().getBytes());
}
```

把 XML 状态机直接渲染成 [Graphviz DOT](https://graphviz.org/) 图。这看似只是个调试小工具，价值却很大：

- **评审**：状态机长什么样，一张图说清，不用读 498 行 XML。
- **回归**：状态迁移若被误改，DOT 输出变化即可发现（可作为 golden file 比对）。
- **文档**：图可直接贴进设计文档，永不与代码脱节（因为图是**从配置生成的**，不是手画的）。

这是「配置即文档、图即测试」的思路，正是我们项目文档体系（16 号时序图、13 号排障文档）一直在追求但靠人工维护的东西。

---

## 3. 与本项目逐项对照

| 维度 | Kill Bill | 本项目（Rilapay） | 判定 |
|---|---|---|---|
| 状态机定义位置 | 外置 XML（498 行，8 套） | Java enum + CAS 的 `where status in`（`PaymentStatus`/`RefundStatus`） | 不同流派，各有取舍 |
| 交易类型建模 | 7 类（AUTHORIZE/CAPTURE/PURCHASE/REFUND/CREDIT/VOID/CHARGEBACK）每类独立状态机 | 2 类（支付单 6 态 / 退款单 5 态） | 我们是单商户 APP 支付，7 类过重，不需要 |
| 操作结果维度 | 4 维（SUCCESS/FAILURE/PENDING/EXCEPTION） | 二值推进（CAS 到 PAID/CLOSED/SUCCESS/FAIL） | **它有我们没有的区分**（见 §4） |
| 中间态 | 每类都有 `_PENDING` | 支付用 `PAYING` 近似，退款用 `PROCESSING` | 语义对等，命名不同 |
| 异步完成 | `*Completed` 类族 + 框架喂 operationResult | 两个写入方法：`applyPaymentNotify`（回调）与 `applyQueryResult`（手动查单/补偿共用）；关单分支走 `casClosed` | 都是异步收敛到终态 |
| 补偿 | janitor 扫 PENDING/UNKNOWN + 账号锁 | `CompensationJob`/`RefundCompensationJob` 扫超时 + CAS | **同构**，我们靠 CAS 而非分布式锁 |
| 租户定制 | `StateMachineConfigCache` 支持租户级覆盖 | 无（单商户） | 我们不需要 |
| 可视化/测试 | DOT 导出（配置生成图） | 无，时序图靠人工画在 docs/16 | **明确差距，可低成本补**（见 §4） |
| 并发控制 | `GlobalLocker` 账号锁 + 状态机 | CAS `where status in` 影响行数 | 我们更轻，单库场景够用 |

---

## 4. 可落地借鉴（结合 docs/20 的结论，诚实标注）

docs/20 已确认我们「不落后，只是停在单商户验证档」。Kill Bill 这一轮同样如此——7 类交易、租户覆盖、账号锁都**明确不借鉴**。真正有价值且低成本的有两点：

### 4.1【建议做，低风险】状态机可视化导出 + 回归校验

- **做什么**：写一个测试/工具，把 `PaymentStatus`/`RefundStatus` 的合法迁移（目前散落在各 `casXxx` 的 `from` 集合里）导出成 Mermaid `stateDiagram-v2` 或 DOT 图，作为 golden file 纳入测试。
- **为什么**：本项目状态机的**唯一真相在 CAS 的 `where status in` 集合里**，enum 注释明确写「不在此处维护第二份迁移表」。这是对的（避免双份真相漂移），但代价是**没有一张图能一眼看出全部合法迁移**。Kill Bill 用「从配置生成图」解决了同样矛盾——图不是第二份真相，而是真相的投影。
- **收益**：docs/16 的时序图是手画的，会随代码漂移；自动生成的图永不脱节。新增状态/迁移时若图变了，code review 一眼可见。
- **成本**：约 1 个工具类 + 1 个测试，不动任何业务代码。可加到 `docs/20` 改进清单的 P2 可选档。

### 4.2【记入考量，暂不做】区分 FAILURE 与 EXCEPTION

- Kill Bill 把「渠道明确拒绝」（FAILURE→`_FAILED`）和「系统/渠道异常、结果未知」（EXCEPTION→`_ERRORED`）分开。我们目前支付侧统一 `CLOSED`、退款侧统一 `FAIL`。
- **价值点**：结果未知（`_ERRORED`/`UNKNOWN`）的订单恰恰是最该进补偿查单的——我们现在的补偿靠时间阈值扫描，没有显式区分「已知失败」和「未知待查」。
- **但**：引入新状态会牵动状态机、对账、控制台、文档全线（docs/16、docs/01 状态机章节），对单商户验证系统属于过度设计。**记录为认知，不落地**。若未来多渠道/高并发再评估。

### 4.3 明确不借鉴（避免盲目照搬）

| Kill Bill 机制 | 不借鉴理由 |
|---|---|
| 7 类独立交易状态机 | 我们是 APP 支付单一场景，`PAYING`/`PROCESSING` 已够 |
| XML 外置 + 租户覆盖 | 单商户、状态机简单，Java enum 更直接；XML 反而增加解析层 |
| `GlobalLocker` 账号级分布式锁 | 单库 H2，CAS 影响行数已足够，引锁是负担 |
| Janitor 通知队列 | 我们的定时补偿 + CAS 已覆盖同类需求 |

---

## 5. 四步精读的完整版图（更新 docs/20 的结论）

| 步骤 | 对象 | 学到的核心 | 对项目结论 |
|---|---|---|---|
| 1（`18`） | payment-gateway | SPI 路由、幂等双保险 | 其缺的 4 项（金额/币种校验、退款回调、防超退、补偿）我们都已有 |
| 2（`19`） | DaxPay | 生产 fail-fast、沙箱分态、统一签名 | 三态同构；唯一必做是 fail-fast（且我们已有 `SecurityStartupCheck`，只需加开关） |
| 3（`20`） | 横向汇总 | 12 维对照 + 改进清单 | 不落后，1 项明确差距（fail-fast） |
| 4（本文） | Kill Bill | 状态机外置、DOT 导出、四维操作结果 | 补偿机制同构；新增 1 个低成本可选项（状态机可视化导出），1 个认知项（FAILURE/EXCEPTION 区分） |

**总判断不变，且更稳固**：本项目在「单商户支付验证」赛道上的工程完整度，对标这四个对象（两个中国网关、一个国际计费平台）都不落下风。 Kill Bill 这一轮没有推翻 docs/20 的任何结论，只补充了一个「状态机如何被验证」的新视角和一个 P2 可选项。

---

## 6. 关联文档

- 前序：`18-benchmark-payment-gateway.md`、`19-benchmark-daxpay.md`、`20-benchmark-summary-and-action-list.md`
- 基准评审：`03-open-source-payment-benchmark-review-v0.1.md`（§B2 为 Kill Bill 摘要，本文为精读版）
- 项目状态机：`16-alipay-payment-refund-sequence.md`（§3 状态机速查）、`01-payment-requirements-v0.1.md`（§1.5）
- 可落地清单：`20-benchmark-summary-and-action-list.md`（本文 §4.1 建议加入其 P2 可选档）
