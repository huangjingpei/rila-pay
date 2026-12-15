# 24 · 开源对标成果吸收与残留差距（一页版）

> 汇总 `18~22` 四轮精读（payment-gateway、DaxPay、Kill Bill、Jeepay）的最终落地状态与未借鉴项。
> 核对日期：2026-12-16；当前提交 `bd1c41a`。

## 一、已吸收（3 项，均为内部改动，无新接口/页面/依赖）

| 来源 | 借鉴内容 | 落地位置 | 性质与默认行为 |
|---|---|---|---|
| DaxPay | 生产 fail-fast 自检（收集全部违规项一次性拒绝启动） | `SecurityStartupCheck` + `RILAPAY_PRODUCTION_HARDENING` | 默认 `false` 只告警；开启且 `channel-mode=real` 时才阻断启动 |
| payment-gateway | 回调应答格式归渠道（`notifySuccessBody`/`notifyFailBody`） | `PaymentChannelAdapter` 各实现 + `NotifyApiController` | 行为不变的清理 |
| Jeepay | 补偿/超时任务限量批处理，每轮最多 100 条、最早优先 | `CompensationJob`、`RefundCompensationJob`、各 `findTop100...Asc` | 防御性改动 |

另有 5 项经精读核实为本项目**已有且更完整**：回调金额/币种校验、退款累计防超退、幂等留档、`MOCK/SANDBOX/REAL` 三态渠道、退避与 `DEAD` 死信。

## 二、对方强于我们、但未借鉴

| 维度 | 对方做法 | 本项目现状 | 不借鉴的原因 |
|---|---|---|---|
| 状态机语义 | Kill Bill 区分 FAILURE（明确失败）与 EXCEPTION（结果未知） | 未支付统一 `CLOSED`、退款统一 `FAIL`，结果未知靠时间阈值补偿查单 | 真实弱一档，但有补偿兜底；加状态会牵动对账/控制台/文档，收益不足 |
| 启动校验 | DaxPay 在 `ApplicationContext` 创建前校验，覆盖面更广（swagger/actuator/默认管理员） | 启动后检查 4 项，仅 `real` 生效 | 单 JAR 无 swagger/暴露 actuator，可查项本就这些 |
| 沙箱隔离 | DaxPay 用部署级约束，生产模式禁止开启沙箱 | 配置级 `ALIPAY_SANDBOX` 开关 | 灵活但安全性弱一档，已由 fail-fast 开关弥补 |
| 事件解耦 | Jeepay 用 MQ，通知不占业务线程、可横向扩展 | 进程内 Outbox 事件泵，单实例 | 仅多实例时才需要，现在引入等于增加中间件负担 |
| 通道管理 | Jeepay 两级 Bean 路由、通道参数可配、按动作拆 SPI | 单适配器接口 + 固定两个渠道 | 单商户固定渠道；接入第二渠道形态时再参考 |
| 分账 | Jeepay 有分账模型 | 无 | 不在当前收款范围内 |
| API 验签组织 | DaxPay 用切面统一验签/防重放，审计日志在 finally 吞异常 | Filter 完成验签/防重放，功能对等 | 只是组织方式差异；单项目下不值得重构 |

`payment-gateway` 整体最弱：回调不校验金额/币种、退款不防超退、补偿兜底为空，三项正好是本项目强项，除 SPI 分层思路外无可借鉴。

## 三、项目完整度判断

- **支付核心**（单商户、自有 App、支付宝+微信）：已闭环，功能完整。
- **生产级系统**：仍不完整，真正缺口如下，均与开源项目借鉴无关：
  1. 微信支付从未真实跑过（线上 `MOCK`，无真实商户号与证书）；
  2. 支付宝仍为沙箱配置，未切生产；
  3. Android 请求验签为 `stub`，开启 `RILAPAY_API_SIGNATURE_ENABLED` 会全部 401；
  4. H2 单文件库、单机部署，无备份与高可用；
  5. 告警只落库/日志，无主动通知。

## 四、结论

四个项目可借鉴点已提取完毕；后续工作应聚焦**把真实渠道跑通**，不再从对标项目扩充待办。
