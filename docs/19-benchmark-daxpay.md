# 开源网关逐项精读 · DaxPay（Gitee / Dromara）

> 关联文档：`18-benchmark-payment-gateway.md`（第 1 步）、`03-open-source-payment-benchmark-review-v0.1.md`（初版对标）、`13-alipay-sandbox-before-prod.md`（本项目沙箱实践）。
> 本文是「一步一步深入分析」的**第 2 步**。源码克隆在项目外 `Downloads/rilapay-benchmark/dax-pay/`，不进本项目 git。
> 所有结论基于实际源码，标注文件路径。

## 0. 项目定位与选它的理由

| 项 | 值 |
|---|---|
| 项目 | `dromara/dax-pay`（Gitee 同步镜像） |
| 地址 | https://gitee.com/dromara/dax-pay |
| 许可 | LGPL-3.0-or-later（旧版 Apache-2.0） |
| 规模 | **4791 个 Java 文件**（重，是本项目 30+ 类的百倍量级） |
| 技术栈（4.x） | JDK 25+ / Spring Boot 4.2.x / PostgreSQL 14+ / Redis 7+ / Artemis MQ |
| 架构 | **主应用编排 + 通道子应用对接**（第三方 SDK 下沉到独立部署的 channel 子应用） |
| 渠道 | 支付宝、微信、银联商务、抖音直连 + 一堆聚合通道（商业扩展包） |

**为什么读它**：它不是我们的同类（我们是单商户自用 H2 单体，它是多商户服务商平台），但有三个设计**和我们的痛点直接相关**且做得比我们系统：

1. **沙箱/生产部署级隔离 + 启动期 fail-fast** —— 我们靠 `ALIPAY_SANDBOX` 开关 + 三态渠道，但没有启动期强校验；
2. **统一开放 API 的签名 + 防重放切面** —— 我们有 `X-Signature`，可对照它的切面实现；
3. **多渠道策略工厂 + 路由快照** —— 我们的渠道是固定配置，它展示了「平台化」时该怎么抽象。

> 诚实结论先行：**它是一个「重一档到两档」的支付中台，绝大多数设计不适用于当前项目**。本步的价值是精准挑出「那 2-3 个即使小项目也值得借鉴的机制」，而不是照搬它的架构——照搬会把单机 H2 项目变成需要 PostgreSQL+Redis+MQ+多应用的庞然大物。

---

## 1. 值得借鉴的机制一：生产部署 fail-fast 校验器

`daxpay-platform/.../common-config/.../DeploymentModeEnforcer.java` 实现了 Spring Boot 的 `EnvironmentPostProcessor`，在 **ApplicationContext 创建之前**运行（官方 fail-fast 扩展点）。核心逻辑：

```java
public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication app) {
    String mode = resolveMode(env);   // 显式配置 > profile 含 prod 推断
    if (!"PROD".equals(mode)) return;  // DEV 模式跳过，保持开发体验

    List<String> errors = new ArrayList<>();
    checkBooleanFalse(env, "daxpay.platform.config.sandbox-enabled", true, "沙箱环境全局开关", errors);
    checkBooleanFalse(env, "daxpay.platform.starter.auth.enable-admin", true, "超级管理员登录", errors);
    checkBooleanFalse(env, "springdoc.api-docs.enabled", true, "OpenAPI 文档", errors);
    checkActuatorEndpoints(env, errors);       // actuator 敏感端点黑名单
    checkTransportKey(env, CHANNEL_ONE_TRANSPORT_KEY, errors);  // 传输密钥不得用 dev 默认值
    ...
    if (!errors.isEmpty()) throw new IllegalStateException(buildFailureMessage(...));
}
```

设计要点（源码注释里写得非常清楚，值得整段学）：

- **收集所有违规后一次性抛异常**，避免「修一个重启再发现一个」——这是 fail-fast 的人性化细节。
- **只校验、不覆盖**：框架不偷偷改配置，运维必须自己在 `application-prod.yml` 关闭开发态开关，全程透明。
- **校验 dev 默认密钥**：仓库内公开的 `0123456789abcdef...` 若在生产沿用，等于传输加密形同虚设——直接拒绝启动。
- 部署模式推断逻辑抽成 `DeploymentModeResolver`，运行期业务复用同一口径，不重复实现。

**对照本项目**：我们有 `RILAPAY_CHANNEL_MODE=auto/mock/real`、沙箱开关、`security.api-signature-enabled`、`event-secret` 默认值 `dev-event-secret-change-me`。**问题**：这些危险默认值在生产忘了改，我们**只在日志告警、不阻止启动**（回顾文档 13：notify IP 白名单缺失是"写告警但不静默放过"）。

> ✅ **可落地借鉴（高价值、小改动）**：给本项目加一个轻量 `ProductionGuard`（`EnvironmentPostProcessor` 或启动 `ApplicationRunner`），在 `real` 渠道模式下校验：`event-secret` 非 dev 默认值、notify IP 白名单非空、`api-signature-enabled=true`、console admin-token 非弱值。违规 fail-fast。这与我们已经做的「渠道熔断」「网关错误分类」是同一条"不让错误配置静默通过"的思路，且不需要引入任何新依赖。**建议纳入步骤 3 的改进清单。**

## 2. 值得借鉴的机制二：统一开放 API 的签名 + 防重放切面

`daxpay-payment/.../unipay/aop/PaymentVerifyAspect.java` 用 `@PaymentVerify` 注解 + AOP `@Around` 统一处理所有开放 API：

```java
private Object doVerify(ProceedingJoinPoint pjp) throws Throwable {
    Object param = pjp.getArgs()[0];
    if (param instanceof MerchantPaymentCommonParam paymentParam) {
        reqId = paymentParam.getReqId();
        ValidationUtil.validateParam(paymentParam);                    // 1. 参数校验
        merchantContextLoader.initMch(paymentParam.getMchNo());       // 2. 商户身份入上下文
        paymentSignService.signVerify(paymentParam);                  // 3. 签名校验
        paymentReplayProtectService.verify(paymentParam, paymentParam.getMchNo()); // 4. 防重放
    }
    // finally 发布 UnipayApiAccessLogEvent 审计日志（失败吞异常，不影响主流程）
}
```

要点：验签、商户身份、防重放（nonce 一次性消费 + 时间窗口）**三件事一个切面搞定**，业务方法零侵入；审计日志在 finally 发布且吞异常，不因日志失败影响支付。

**对照本项目**：我们有 `ConsoleAuthFilter`（控制台 token）、`X-Signature` RSA 校验 + 时间戳/nonce 防重放（`rilapay.security`）、`Idempotency-Key`。功能对等，但我们散落在 Filter 和配置里，没有用切面统一。我们不做多商户，所以 `initMch` 那套不需要。**结论：功能上我们不缺，切面只是组织方式；单项目下不值得为此重构。唯一可借鉴的是"审计日志在 finally 发布且吞异常"这个健壮性细节。**

## 3. 值得借鉴的机制三：通道策略工厂 + 路由快照

DaxPay 每个渠道有 `pay/refund/refundSync/sync` 四类 Service（如 `AlipayPayService`、`AlipaySyncService`），通过 `PaymentStrategyFactory` + `AbsNormalPayStrategy` 策略模式分派。`NormalPayService.payInternal()` 里注入了 `PayRouteService`（路由）、`SensitiveWordCheckService`（敏感词）、`PayRiskAssistService`（风控）、`LockExecutor`（分布式锁）——支付编排是**插件式**的。

`PayEnvEnum` 定义了 `PROD/SANDBOX/NONE` 三态，`AlipayOpenApiClient` 按 `sandbox` 布尔量切网关：
```java
private static final String GATEWAY_PRODUCTION = "https://openapi.alipay.com/gateway.do";
private static final String GATEWAY_SANDBOX  = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";
String gateway = sandbox ? GATEWAY_SANDBOX : GATEWAY_PRODUCTION;
```

**对照本项目**：我们的 `ChannelMode.MOCK/SANDBOX/REAL` 三态与它的 `PROD/SANDBOX/NONE` 高度同构——都认识到"沙箱不是生产的子集，而是需要独立隔离的一态"。我们的 `ALIPAY_SANDBOX` 切 `openapi-sandbox.dl.alipaydev.com` 与它用的是**同一个沙箱网关**。这印证了我们的实现是行业共识。

> 值得注意的一点：它的沙箱隔离是**部署级**（PROD 模式启动即禁止 sandbox-enabled=true），我们是**配置级**（同一份配置切开关）。后者灵活但风险高——正是它 fail-fast 要防的场景。这进一步支撑机制一里给本项目加 ProductionGuard 的建议。

## 4. 它比我们重在哪（明确不借鉴的部分）

| 维度 | DaxPay | 本项目 | 判断 |
|---|---|---|---|
| 部署形态 | 主应用 + 3 个通道子应用 + 前端/H5，5+ 进程 | 单 JAR + 单机 Nginx | **不借鉴**，单体够用 |
| 数据库 | PostgreSQL 14+ | H2 单文件 | **不借鉴**，H2 满足验证场景 |
| 中间件 | Redis 7 + Artemis MQ + OpenTelemetry | 无 | **不借鉴**，过度设计 |
| 商户模型 | 多商户 + 服务商 + 数据行级隔离 | 单商户自用 | **不借鉴** |
| 通道数量 | 16+ 直连 + 聚合通道 | 支付宝实 / 微信 MOCK | **不借鉴** |
| JDK | 25+ | 17 | 升级成本高，无收益 |

## 5. 它证实我们做对的部分（复述一遍，强化信心）

- **沙箱/生产严格分态**：它也用独立枚举 + 独立网关，我们的三态设计同构。
- **签名 + 防重放 + 幂等**：它用切面、我们用 Filter/CAS，功能对等。
- **渠道 I/O 与编排分离**：它用子应用隔离 SDK、我们用 Adapter 层隔离，思想一致。
- **不把网关抖动当渠道故障**：我们有熔断 + `GATEWAY_TRANSIENT` 分类；它靠通道子应用隔离故障域——不同解法，同一目标。

---

## 6. 本步结论

**一句话**：DaxPay 是「支付中台完整形态」的样板，读它的正确姿势是**只取三颗珠子**——① 生产 fail-fast 校验器（强烈建议落地到本项目）、② 签名/防重放切面的健壮性细节（可选）、③ 沙箱独立分态的行业共识确认；其余的重架构明确不碰。

**桥接步骤 3**：第 1 步（payment-gateway）反向确认我们"回调安全"做对了，第 2 步（DaxPay）给出一个**真正值得抄的小机制**（ProductionGuard）。步骤 3 将把两步的发现 + `docs/03` 的既有结论，收敛成一份**带优先级的改进清单**，明确哪些做、哪些不做、为什么。
