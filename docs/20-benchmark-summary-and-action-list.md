# 三步精读总结与改进清单

> 关联文档：`18-benchmark-payment-gateway.md`（第 1 步）、`19-benchmark-daxpay.md`（第 2 步）、`03-open-source-payment-benchmark-review-v0.1.md`（初版评审）、`15/16/17`（沙箱准备/时序/密钥）。
> 本文是「一步一步深入分析」的**第 3 步（收尾）**：把三步发现 + 既有评审收敛成一份**可执行、有优先级、明确「做/不做」**的清单。
> 结论基于实际源码核对，每条都标了本项目的对应文件与行号。

---

## 1. 三步走完了，我们到底看清了什么

| 步骤 | 对象 | 定位 | 最大收获 |
|---|---|---|---|
| 1 | payment-gateway（30 类，SB3） | 入门级网关范本 | **反向确认**：它的回调无金额/币种校验、退款回调未处理、无累计防超退、无补偿查单——这四点本项目全都有 |
| 2 | DaxPay（4791 类，SB4.2） | 完整支付中台 | **一个真值得抄的机制**：生产 fail-fast 校验；其余重架构明确不碰 |
| 前置 | `docs/03` 初版评审（11 个项目） | 行业全景 | Jeepay 是唯一值得逐行读的架构范本；IJPay 高 star 但无统一抽象；Kill Bill 状态机外置最实用 |

**一句话总览**：**当前项目在"单商户自用支付验证系统"这个赛道上，工程完整度高于两个被推荐对象的同类能力**——我们在回调安全、退款防超退、补偿兜底、熔断降级、文档体系上都不落后，真正值得补的只有**一两个小而关键的机制**。这不是自我安慰，是三个项目逐项对照后的事实。

---

## 2. 一张表看清「我们 vs 三个参照」

| 能力维度 | 本项目 Rilapay | payment-gateway | DaxPay | 判定 |
|---|---|---|---|---|
| 渠道抽象 | `PaymentChannelAdapter`（10 抽象方法 + 1 默认方法）+ 能力探测（三态） | `PaymentChannelHandler` SPI 注册表 | 策略工厂 + 通道子应用 | 我们够用；SPI 清单可参考 |
| 回调验签 | ✅ RSA2 + 来源白名单 | ✅ RSA2 | ✅ RSA/RSA2 + 双向 | 对等 |
| **回调金额/币种校验** | ✅ `AMOUNT_MISMATCH`/`CURRENCY_MISMATCH` | ❌ 无 | ✅（未逐行核） | **我们领先** |
| **退款回调处理** | ✅ `applyRefundNotify` + 累计口径兼容 | ❌ 完全缺失 | ✅ 独立 refundSync | **我们领先** |
| **累计退款防超退** | ✅ `reserveRefundAmount` CAS 预占 | ❌ 只校验单笔 | ✅ | **我们领先** |
| **补偿查单** | ✅ 支付+退款双 Job，15s | ❌ TODO 未做 | ✅ | **我们领先** |
| 熔断/网关错误分类 | ✅ `GATEWAY_TRANSIENT` + 熔断阈值 | ❌ 无 | 通道子应用隔离故障域 | **我们领先** |
| 幂等 | ✅ Idempotency-Key + CAS + Outbox | ✅ Redisson 锁 + 乐观锁 + 唯一索引 | ✅ 切面的 nonce 防重放 | 对等（手段不同） |
| 对账 | ✅ `ReconDailyJob` + Vue 对账页 | ❌ TODO 未做 | ✅ 对账模块（重） | 我们够用 |
| **启动期危险配置校验** | ✅ `SecurityStartupCheck`：默认只告警；打开新增 `production-hardening` 开关后 fail-fast 拒绝启动 | ❌ 无 | ✅ **fail-fast 拒绝启动** | 差距已补齐（开关默认关，按需开启） |
| 部署形态 | 单 JAR + H2 + Nginx | 单应用 + MySQL/Redis | 5+ 应用 + PG/MQ | 单体够用，不追平 |
| 前端 | Vue3 运营控制台 | 无（纯 API） | 双端 + H5 | 我们领先 |

---

## 3. 改进清单（按优先级，明确做/不做）

### ✅ 建议做（P1，小而关键）

**改进 1：给启动自检加一个 fail-fast 开关（✅ 已落地，2026-12-16）**
- **来源**：第 2 步 DaxPay 的 `DeploymentModeEnforcer`。
- **原状**：`config/SecurityStartupCheck.java` 检查了 IP 白名单、默认 `event-secret`、验签开关、沙箱状态，但只告警不阻塞。
- **实际落地**：
  - 新增配置 `rilapay.security.production-hardening`（环境变量 `RILAPAY_PRODUCTION_HARDENING`，默认 `false`）。`false` 时行为与原来完全一致：只写 `alert_record` + 日志。
  - 设为 `true` 且 `rilapay.channel-mode=real` 时，启动自检先写完告警，再**收集全部违规项一次性抛出 `IllegalStateException` 拒绝启动**（不会修一项重启才发现下一项）。触发项共 4 类：
    1. 回调来源 IP 白名单为空；
    2. 事件推送仍用默认密钥 `dev-event-secret-change-me`；
    3. 调用方请求验签 `api-signature-enabled=false`；
    4. 任一渠道实际模式不是 `REAL`（`SANDBOX`/`MOCK`，覆盖「忘了关沙箱」与「配置缺失回落 mock」）。
  - `production-hardening=true` 但 `channel-mode` 不是 `real` 时不做 fail-fast，只打一条 WARN 说明开关不生效；`auto`/`mock` 环境不会被误伤。
- **测试**：`SecurityStartupCheckTest` 新增 5 个用例（默认关不阻断、真实模式收集全部 3 项安全违规、非 REAL 渠道被拒、auto 模式只告警、安全配置 + 全 REAL 放行）；后端测试 49 项全绿。

### 🔵 建议做（P2，锦上添花，可选）

**改进 2：把回调应答格式收归渠道适配器**
- **来源**：第 1 步 payment-gateway 的 `buildNotifyResponse` 设计。
- **现状**：本项目在 `NotifyApiController` 集中返回应答；支付宝 `success`、微信 `{"code":"SUCCESS","message":"成功"}` 的应答格式由控制器按渠道方法直接返回。
- **改法**：给 `PaymentChannelAdapter` 加 `notifySuccessBody()/notifyFailBody()` 默认方法，控制器按渠道取。渠道增多时收益才显现——**当前只有一个真实渠道，优先级低**。

**改进 2b：状态机合法迁移导出图 + 回归校验（来自第 4 步 Kill Bill，`docs/21 §4.1`）**
- **做什么**：加一个测试/工具，把 `PaymentStatus`/`RefundStatus` 各 `casXxx` 里合法的 `from → to` 迁移导出为 Mermaid/DOT 图作为 golden file；状态机迁移改动时图随之变化，便于 review。
- **不改业务代码**，只新增测试/工具类。

**改进 3：SPI 注册表（远期，不做）**
- 第 1 步的 `PaymentChannelRouter` 和第 2 步的策略工厂都指向"渠道可插拔"。但本项目是单商户自用、渠道固定（支付宝实/微信 MOCK），做注册表属于过度设计。**明确记为"若未来产品化为多商户平台再考虑"，现在不做。**

### ❌ 明确不做（避免被带偏）

| 参照对象的做法 | 不做的理由 |
|---|---|
| DaxPay 主应用+3 通道子应用、PG、Redis、Artemis MQ | 单机 H2 验证场景，多进程+中间件是数量级的运维负担 |
| DaxPay JDK25 升级 | 本项目 JDK17，升级无收益、有兼容风险 |
| 多商户/服务商/分账/代理商 | 项目定位是企业自用公户收款，非支付平台 |
| 抄 payment-gateway 的 Redisson 分布式锁 | 单实例 CAS + 唯一索引已够，引入 Redis 是净负担 |
| 把渠道 I/O 放进事务（payment-gateway 的做法） | 我们已用熔断+异步回调收敛规避，不要倒退 |

---

## 4. 一份"我们已做到"的自检（防止重构时退化）

三步对照里，以下 6 项是**我们领先于参照对象**的资产，后续任何重构都**不得退化**：

1. 回调金额校验（`PaymentService.java:447-458`；查单路径 `:388-398`）
2. 回调币种校验（`PaymentService.java:432-446`）
3. 退款累计防超退 CAS 预占（`RefundService.java:133-140`）
4. 退款回调 `send_back_fee` 本笔优先 / `refund_fee` 累计兼容（P0 修复）
5. 支付 + 退款双补偿查单 Job（15s 间隔）
6. 熔断 + `GATEWAY_TRANSIENT` 网关错误分类（`fe81310`）

> 这些恰恰是 payment-gateway 缺失、DaxPay 用重型架构才做到的——我们用轻量单机实现同样效果，是本项目性价比最高的部分。

---

## 5. 三步总结论

**方向判断**：抬头看完三个方向，结论是**当前项目走在对的路上，不需要大改**。它原本是一个"在单商户赛道上工程完整度很高、只差一个生产防护开关"的系统。

**唯一明确动作**：落地改进 1（fail-fast 开关），已于 2026-12-16 完成并提交（默认关，不影响现有环境）。其余改进项均为 P2 可选或明确不做，未改代码。

**后续可选**（等你拍板，不自动执行）：
- A. 上线真实收款前把 `RILAPAY_PRODUCTION_HARDENING=true` 打开，配齐三项安全配置并确认所有渠道为 `REAL`，验证启动拒绝/放行行为；
- B. 继续做 P2 可选项（如回调应答收归适配器、状态机迁移图、补偿查单分页）。

---

> 三步文档 `18/19/20` 均已提交，源码克隆在仓库外不污染 git。整个"一步一步 + 每步存档"的计划到此为一个完整闭环。
