# 13 · 支付宝沙箱先行：支付 + 退款闭环，验证通过后再切生产

支付宝风控要求：**先用沙箱把支付和退款都跑通，才允许在生产环境收款**。
沙箱不需要审核、不需要营业执照、当天就能做。

沙箱与生产的差别只有三样：网关地址、APPID、支付宝公钥。接口路径、签名算法、回调机制完全相同，
所以沙箱里验证过的调用链，切生产时只需换配置，代码零改动。

> **支付宝沙箱文档导航**（按阅读顺序）
> - 本文（13）：**总览与排障实录**——为什么先沙箱、三件套怎么拿、踩过的坑与切生产清单。
> - `15-alipay-sandbox-preparation.md`：**准备工作清单**——逐项列出要准备的资料、密钥、账号、配置项，附开跑自检表。
> - `16-alipay-payment-refund-sequence.md`：**支付/退款时序**——多角色时序图、逐参数说明、异步/并行机制。
> - `17-alipay-keys-signing.md`：**密钥机制**——三把密钥如何驱动签名与验签（可整篇贴用）。
> 一份讲「怎么做与踩坑」，后三份讲「准备什么、怎么流转、密钥原理」，按需查阅。

---

## 一、代码侧已支持（不用你改）

| 项 | 实现 |
| --- | --- |
| 沙箱网关 | `AlipayAdapter#gatewayUrl`：`ALIPAY_SANDBOX=true` 时强制 `https://openapi-sandbox.dl.alipaydev.com/gateway.do` |
| 模式区分 | 新增 `ChannelMode.SANDBOX`。沙箱**不会**被报成 `REAL`，`capabilities` 返回 `"mode":"SANDBOX"` |
| 启动告警 | 沙箱模式会打 `CHANNEL_SANDBOX` 告警：*接口与回调真实，资金虚拟，不会进入对公账户* |
| 部署脚本 | `deploy.sh` / `preflight.sh` 识别 SANDBOX 并提示，不再只认 MOCK |
| 联调脚本 | `create-test-order.sh`（建单）、`refund-test-order.sh`（退款） |

> 为什么一定要区分 SANDBOX 和 REAL：沙箱里付 0.1 元，支付宝会显示"支付成功"，
> 但钱是虚拟的、不进对公账户。如果程序报 `REAL`，你会以为第一笔真实收款已经通了。

本地实测（假 APPID，验证请求确实出网到沙箱）：

```
渠道 ALIPAY 使用真实适配器（官方 SDK 直连），模式=SANDBOX（官方沙箱（接口真实，资金虚拟，不进对公账户））
告警[WARN] type=CHANNEL_SANDBOX ... 测完后把 ALIPAY_SANDBOX 改回 false 再切生产
下单成功 outTradeNo=RTEST... channel=ALIPAY scene=APP mode=SANDBOX nextAction=SDK
alipay_trade_query_response: {"code":"40002","sub_code":"isv.invalid-app-id"}   ← 沙箱网关真实应答
```

## 二、你要做的：拿沙箱三件套

开放平台控制台 → 左侧最下方 **沙箱**（网址 `open.alipay.com/develop/sandbox/app`）。

### 1. 沙箱 APPID

沙箱应用页顶部就有，形如 `90210001xxxxxxxx`。
**它不是生产 APPID**，两者不能混用：拿沙箱 APPID 打生产网关必报 `isv.invalid-app-id`（已实测）。

### 2. 上传应用公钥 → 换回「沙箱支付宝公钥」

同一个页面 → **接口加签方式 → 公钥 → 设置/查看**：

- 上传的**应用公钥**：还是我们生成的那一把
  `backend/config/certs/alipay_app_public_key.pem`（沙箱与生产共用同一对密钥完全没问题）
- 保存后页面显示的**支付宝公钥**：这是沙箱的，复制下来交给我存成
  `backend/config/certs/alipay_public_key.sandbox.pem`

生产环境的支付宝公钥是**另一个值**，切生产时再换。这也是最容易被忽略的一步：
拿沙箱公钥去验生产回调 → 全部验签失败；拿生产公钥验沙箱回调 → 同样失败，而报错只有 `SIGN_ERROR`。

### 3. 沙箱买家账号

同页面 → **沙箱账号**：有买家账号（形如 `xxx@sandbox.com`）、登录密码、支付密码。
余额不足时点「充值」。

手机上要**用这个买家账号登录「支付宝客户端沙箱版」**才能付沙箱单（官方明确：沙箱账号只能登录沙箱版客户端，
用正式版支付宝会提示「账户不存在」）：

1. 开放平台控制台 → 开发工具推荐 → **沙箱 → 沙箱工具 → 支付宝客户端沙箱版**，用手机扫码下载安装。
   实测包名 `com.eg.android.AlipayGphoneRC`，**可与正式版共存**；装前用
   `aapt dump badging xxx.apk | grep package` 看一眼包名即可确认。
2. 打开沙箱版（图标带「沙箱版」字样）→ 账号密码登录：`xxx@sandbox.com` + 沙箱登录密码 → 支付密码同页面。
3. 客户端 SDK 环境**无需手改**：`MainActivity` 按服务端 `/v1/capabilities` 返回的支付宝 `mode`
   自动调用 `EnvUtils.setEnv(SANDBOX/ONLINE)`；启动时先用 `AppConfig.ALIPAY_SANDBOX_FALLBACK` 兜底，
   能力查询回来后再按真实 mode 校准。官方要求 APP 支付沙箱测试必须在客户端切 SDK 环境，
   这一步已自动化。详见本节末「切生产」说明。

**用你自己的真实支付宝账号去付沙箱单，一定失败**——这是沙箱验证最常见的"卡住"原因。

## 三、拿到三件套后我执行的命令

```bash
# 1. 沙箱配置（APPID + 沙箱公钥 + 开关）
#    backend/config/rilapay.env:
#      ALIPAY_APP_ID=90210001xxxxxxxx
#      ALIPAY_SANDBOX=true
#    backend/config/certs/alipay_public_key.sandbox.pem  ← 沙箱支付宝公钥
#    并把 ALIPAY_PUBLIC_KEY_PATH 指向这个沙箱文件

cd backend/deploy/tencent && bash deploy.sh --sync-config --full
bash deploy.sh --status        # ALIPAY 必须 mode=SANDBOX
```

`--status` 显示 `SANDBOX` 才继续；显示 `MOCK` 说明 APPID 或密钥没配对，先看 `reasonMessage`。

### 4. 沙箱支付

```bash
cd backend/scripts
bash create-test-order.sh      # 沙箱 0.1 元（10 分）
```

手机装 `app-debug.apk` → 金额框 `0.1` → 点「支付宝支付」→ 用**沙箱买家账号**付款。

验收：订单 `status=PAID`、`channelTradeNo` 非空；沙箱页「交易查询」能查到同一笔 0.10 元。

### 5. 沙箱退款（支付宝要求一起验证）

```bash
bash refund-test-order.sh <outTradeNo>       # 全额退
REFUND_FEN=1 bash refund-test-order.sh <outTradeNo>   # 部分退 1 分
```

验收：`POST /v1/refunds` 返回 `code=0`；订单 `refundedAmount=10`、`status=REFUNDED`；
沙箱交易查询里能看到退款记录。

### 6. 查看资金明细（本地库只读汇总，不停服）

```bash
cd backend/scripts
bash sandbox-funds.sh          # 汇总 + 最近 20 笔订单 + 最近 20 笔退款
```

输出字段：订单状态、实收 `PAID_AMOUNT`、已退 `REFUNDED_AMOUNT`、净入账、渠道交易号；
所有金额单位为**分**（10 = 0.10 元）。

## 四、沙箱通过后切生产（清单，顺序不能乱）

| 步骤 | 操作 | 校验 |
| --- | --- | --- |
| 1 | `ALIPAY_APP_ID` 换成生产 APPID | 与开放平台应用详情页一致 |
| 2 | `ALIPAY_PUBLIC_KEY_PATH` 换成**生产**支付宝公钥 | 不是沙箱那把 |
| 3 | `ALIPAY_SANDBOX=false` | 网关变回 `openapi.alipay.com` |
| 4 | `bash deploy.sh --sync-config --full` | 发布成功 |
| 5 | `bash deploy.sh --status` | ALIPAY `mode=REAL` |
| 6 | `bash create-test-order.sh` | 0.1 元真扣、真进对公账户 |
| 7 | 商家平台交易记录核对 | 能看到同一笔 0.10 元 |

漏掉第 3 步最危险：APPID 和生产公钥都换了，但沙箱开关没关 —— 请求仍然打沙箱网关，
生产 APPID 在沙箱不存在，报 `isv.invalid-app-id`；或者更糟，你以为在收真钱，其实一直收的是虚拟的。

**客户端不再需要重新发版**：Android 的支付宝 SDK 环境（`EnvUtils.setEnv`）已改为从
`/v1/capabilities` 返回的支付宝渠道 `mode` 动态决定 —— 服务端 `ALIPAY_SANDBOX=false` 后，
App 下次启动查询能力时会自动切到 `ONLINE` 正式环境，无需改 `AppConfig`、无需重装 APK。
`AppConfig.ALIPAY_SANDBOX_FALLBACK` 只是 capabilities 查询失败时的兜底（当前为沙箱联调版 true；
正式发布版应设为 false）。日志里搜索「支付宝 SDK 环境已按服务端 mode」可确认实际生效值。

**多笔部分退款回调**（2026-12-15 修复）：支付宝退款通知中 `send_back_fee` 是本笔退款额，
`refund_fee` 是累计总退款额。服务端已改为优先取 `send_back_fee`，并对「已 SUCCESS 的重复回调」
先短路再校验金额，避免第 2 笔起累计金额被误判 `AMOUNT_MISMATCH` 重试到 DEAD。

## 五、沙箱阶段常见错误

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `isv.invalid-app-id` | 沙箱 APPID 打生产网关，或反过来 | 检查 `ALIPAY_SANDBOX` 与 APPID 是否配套 |
| 拉不起收银台 / 提示系统繁忙 | 应用签名或包名与沙箱应用不一致 | 沙箱应用里同样要填 `com.rilapay.demo` + `42db592f113e27131d62f5b634174c66` |
| 付款后订单一直 `PAYING` | 用真实支付宝账号付沙箱单；或回调验签用了生产公钥 | 换沙箱买家账号登录；把 `alipay_public_key` 换成沙箱那把 |
| 回调 `SIGN_ERROR` | 应用公钥/支付宝公钥搞反 | 上传的是应用公钥，验签用支付宝公钥 |
| `40004 ACQ.TRADE_NOT_EXIST` | 沙箱订单号不存在或未真正到渠道 | 确认建单返回 `mode=SANDBOX` 且 `orderStr` 非占位 |
| 沙箱余额不足 | 买家账号没充钱 | 沙箱账号页充值 |

## 六、2026-12-15 实录：沙箱首次接通踩到的 3 个坑

1. **应用公钥与服务器私钥不是一对** → 探针返回 `isv.invalid-signature`。
   用指纹比对定位：`openssl pkey -in 私钥 -pubout -outform DER | openssl dgst -sha256`
   必须等于开放平台「应用公钥」的同一指纹。两把必须同源，否则沙箱、生产都付不了。
   服务端可用 `backend/scripts/ProbeAlipaySandbox.java` 裸探针直接要真实错误码。

2. **老库里 `channel_mode` 列是 H2 `ENUM('MOCK','REAL')`** → 新建沙箱单报 22030
   `Value not permitted for column "('MOCK','REAL')": "SANDBOX"`，却被 `PaymentService`
   的 `catch (DataIntegrityViolationException)` 兜成「订单号冲突且回读失败」。
   修法（针对已有库，停服务后执行）：
   ```sql
   ALTER TABLE PAY_ORDER ALTER COLUMN CHANNEL_MODE SET DATA TYPE ENUM('MOCK','SANDBOX','REAL');
   ```
   H2 Shell 可直接用 fat jar 里的驱动：解出 `BOOT-INF/lib/h2-*.jar` 后
   `java -cp h2-*.jar org.h2.tools.Shell -url "jdbc:h2:file:/opt/rilapay/data/rilapay;MODE=MySQL" -user sa -password "" -sql "..."`。
   新建库不受影响（Hibernate 按新枚举建列）。

3. **沙箱网关偶发 504 / `aop.ACQ.SYSTEM_ERROR`**：沙箱侧不稳定，重试即可；
   以 `ACQ.TRADE_NOT_EXIST`（已验签、仅单不存在）为准判断签名链是否打通。

文档回写：`alipay.trade.app.pay` 还需注意两处参数细节（已修）——
`passback_params` 必须 UrlEncode 后才能发送；`subject` 不可含 `/ = &` 等特殊字符。

## 七、「支付成功 → PAID」回调链路回归验证

线上 `paidOrderCount=0`（沙箱单都卡在 `PAYING`），是因为真实 `TRADE_SUCCESS` 通知只能由
**沙箱版支付宝 + 沙箱买家账号付款**后由支付宝私钥签发。为在不依赖钱包的前提下确认
服务端链路本身正确，提供了一键回归脚本，用「应用密钥对自签」在本地隔离实例完整走一遍。

```bash
cd /e/rilapay/backend && mvn -o -q -DskipTests package
cd /e/rilapay && bash backend/scripts/verify-paid-chain.sh        # 默认 18099 端口
```

脚本做的事（全程隔离，不碰线上配置/数据）：
1. 起一个独立 H2 库 + 独立端口的后端实例，**验签公钥临时指向应用公钥**；
2. 创建一笔支付宝沙箱 APP 订单（10 分）；
3. 用应用私钥按支付宝 RSA2 规则签一条 `TRADE_SUCCESS` 通知，POST `/v1/notify/alipay`；
4. 依次断言：验签 PASS → 回调 `PROCESSED` → 订单 `PAID` + `paidAmount=10` + `channelTradeNo` → 产生支付成功事件；
5. 幂等重投（事件不重复）、金额篡改（400 + `AMOUNT_MISMATCH` 告警）、伪造签名（400 + `SIGN_ERROR`）三项负例。

已实测结果（2026-12-15，6 项全绿）：

| 用例 | 期望 | 实测 |
| --- | --- | --- |
| 正常 TRADE_SUCCESS 回调 | 200 success，订单 PAID | ✅ 状态 PAID，实收 10 分，验签 PASS，事件 1 条 |
| 幂等重投 | 200 success，事件不重复 | ✅ 仍 PAID，事件仍 1 条 |
| 金额篡改（1.00 元） | 400 fail | ✅ 400，日志 `AMOUNT_MISMATCH` CRITICAL 告警 |
| 伪造签名 | 400 fail | ✅ 400，日志 `SIGN_ERROR` 验签失败 |

**结论**：回调链路代码（验签 → 幂等 → 金额/币种校验 → CAS 置 PAID → 事件投递 → 异常拒绝）
已完整验证可用。线上要产生**真实** `PAID`，仍需用沙箱买家账号在沙箱版支付宝完成一笔付款；
付款后本脚本验证过的同一条链路会在生产实例上自动走到 `PAID`，再进控制台订单抽屉发起退款即可。

> 注意：脚本只适用于本地隔离实例（应用私钥能签出通过验签的通知）。线上验签公钥是真正的
> 支付宝公钥，应用私钥签的通知必被 `SIGN_ERROR` 拒绝——这正是验签有效性的证明。

## 八、「你的访问已超时，请稍后再试」= 端环境不匹配（2026-12-15 实录）

点「用支付宝支付」后跳到支付宝、弹出「你的访问已超时，请稍后再试」：
**服务端和 orderStr 都没问题**（实测 `app_id=9021000163685784`（沙箱）、`total_amount=0.10`、
`time_expire` 未过期、签名齐全，手机/本机/服务器时间一致），根因是**端环境错位**：

- 手机装的是**正式版支付宝 12.12.62.8000**，却没有**支付宝客户端沙箱版**；
- 沙箱订单被正式版钱包打开 → 官方明确会报超时类错误。
- 支付宝官方报错文档（opendocs 01rftr / 01rfuj / 01rfue）原文：
  > 沙箱环境测试唤起了支付宝客户端，没有唤起沙箱版客户端……生产环境的支付宝客户端支付沙箱数据导致报错。

**关键认知**：沙箱账号**不能**登录正式版支付宝（报「账户不存在」），
正式版支付沙箱单**必**超时；沙箱 APP 支付**只能**用 Android 沙箱版钱包，且沙箱只支持余额支付。

**解决（唯一路径）**，需要你在开放平台控制台操作，我无法代劳（APK 与账号只在你的控制台）：
1. 打开 `https://open.alipay.com/develop/sandbox/app` → 左侧 **沙箱工具 → 支付宝客户端沙箱版** → 手机扫码下载安装；
   - 实测包名 `com.eg.android.AlipayGphoneRC`，与正式版（`com.eg.android.AlipayGphone`）**不同，可共存**，无需卸载正式版；
     装前用 `aapt dump badging xxx.apk` 核对包名——若下载到的是同包名版本，才需先卸载正式版；
   - 沙箱版图标带「沙箱版」三字，版本应 ≥ 10.3.90.8030。
2. 同页面 **沙箱账号** 取 **买家账号 / 登录密码 / 支付密码**，用账号+密码登录沙箱版（沙箱版只支持账密登录）；
3. 再次点「用支付宝支付」，沙箱版钱包里确认 0.10 元。

**App 侧防呆**：已加沙箱支付前置确认弹窗（`MainActivity.kt`，提交 `3c196e3`）——
沙箱模式下拉起支付前强制提示「必须用沙箱版钱包 + 沙箱买家账号，正式版会报访问超时」，
并给出装正式版时的说明分支，避免再把环境错位误判成网络/服务端故障。
客户端 `EnvUtils.setEnv(SANDBOX)` 已按服务端 `mode` 自动切换，这部分无需改动。

> 装好沙箱版并付款后，同一条回调链路（`docs/13` 第七节验证过的）会在生产实例走到 `PAID`，
> 随后在控制台订单抽屉发起全额/部分退款即可跑通完整闭环。

## 九、50002「依赖不可用」= 网关 504 触发误熔断（2026-12-15 修复，提交 `fe81310`）

连续下单时支付结果偶尔返回 `code=50002 / 依赖不可用`，日志铁证：
```
03:50:08 ChannelCircuitBreaker: 渠道 ALIPAY 连续失败达到阈值，熔断 30 秒
03:50:12 下单失败 code=CIRCUIT_OPEN msg=渠道 ALIPAY 处于熔断期，请稍后重试
```
**因果链**（与「支付中迟迟不变」同源，都是沙箱网关不稳）：
1. `openapi-sandbox.dl.alipaydev.com` 偶发 `504 Gateway Time-out` / 返回 HTML 错误页；
2. 旧 `AlipayAdapter.mapException` 把它归为 `CHANNEL_FAILED`，且签名判断用
   `message.contains("sign")` 过宽（HTML 里的 design/signal 也会命中，误报签名错误）；
3. `GuardedChannelAdapter` 把这些失败计入熔断，连续 5 次即踢开熔断 30 秒；
4. 熔断期内所有下单/查单不打到渠道，直接返回 50002。

**修复（四项，修复时 43 项测试全绿已上线 v20261215035618；2026-12-16 复核补 1 项退款回归用例后共 44 项全绿）**：
- `ChannelError` 新增 `circuitRelevant` 标记；`transientOf()` 用于网关瞬时错误；
- `AlipayAdapter.classifyException` 把 504/5xx/HTML 错误页归为 `GATEWAY_TRANSIENT`
  （`CHANNEL_TIMEOUT` 可重试但 `circuitRelevant=false`），签名匹配改精确关键词；
- `GuardedChannelAdapter` 仅对 `circuitRelevant=true` 的错误计入熔断；
- 熔断阈值 5→10（`RILAPAY_CIRCUIT_FAILURE_THRESHOLD` 可覆盖）、补偿扫描间隔 60s→15s
  （`RILAPAY_COMPENSATION_INTERVAL_MS` 可覆盖），缩短「支付宝已成交、系统仍支付中」窗口。

**结论**：50002 是保护机制被沙箱抖动误触发，不是签名配置错，也不是真的支付失败。
修复后网关抖动不再踢熔断；若仍频繁 50002，说明渠道确有持续故障，应看日志里的
真实 `channelCode` 而非熔断表象。

> 包名口径已统一到第二节与第八节：本次下载的沙箱版包名是 `com.eg.android.AlipayGphoneRC`，
> 与正式版不同、可共存。开放平台通用文档说「同包名不能共存」是旧口径，以实际 APK 为准，
> 装前先用 `aapt dump badging` 看包名。
