# Rilapay 真实测试步骤手册（v0.1）

| 项 | 内容 |
| --- | --- |
| 文档编号 | 09 |
| 状态 | Draft。第 3 章（mock 全链路）**现在即可执行**；第 4~8 章需要真实商户参数，阻塞项见 `08-environment-checklist-v0.1.md` §7 |
| 编写日期 | 2026-12-12 |
| 适用范围 | `backend`（统一支付服务端）+ `static/` 内置演示页面（H5、PC 扫码、看板、模拟收银台） |
| 上游依据 | `01-payment-requirements-v0.1.md` §4 测试与验证方案（4.1~4.7）；`02-unified-payment-api-v0.1.md` §1 通用约定、§2 P1~P14、§3 事件机制 |
| 编号说明 | `03`/`04` 已被既有文档占用（详见 08 §0），本手册编号为 09 |
| 口径约定 | **"支付成功"只有一个判据**：P2 查询（`refresh=true`）或以验签通过的回调为准。SDK 回执、页面跳转、二维码被扫、`returnUrl` 参数都**不是**支付结果 |

---

## 0. 阅读前提

1. **执行顺序**必须是：mock 全链路（§3）→ 支付宝沙箱（§5.1）→ 微信真金小额（§4）→ 支付宝生产小额（§5.4）→ T+1 对账（§7）→ 验收（§10）。跳过 mock 直接上真实渠道，会让排障时无法区分"代码问题"和"资质问题"。
2. **测试单号统一带前缀 `TEST`**（如 `TEST20261212001`），便于从渠道账单里一眼区分测试流水；金额一律 `0.01` 元（100 分）起，部分退款用例用 1.00 元。
3. **不允许伪造结论**：未获密钥/资质时，对应章节标记"阻塞"，不得用 mock 结果替代真实渠道验收（08 §7）。
4. 微信 APIv3 **没有公开沙箱**（01 §4.2）：微信侧只能"官方 SDK 离线单测 + mock 全链路 + 真金小额"三段组合。本文所有微信真实用例都按"真金 + 立即退款"设计。

---

## 1. 测试分层与手段

| 层级 | 环境 | 手段 | 当前可执行 | 覆盖的契约点 |
| --- | --- | --- | --- | --- |
| L1 单元/集成 | 本机 | `mvn -B test`（7 个用例，内存 H2，随机端口） | ✅ | 幂等、验签、状态机、乱序、金额篡改、部分退款累计、对账差异 |
| L2 Mock 联调 | 本机 | mock 渠道 + 内置收银台 + 看板（§3） | ✅ | 全链路（下单→回调→事件→退款→对账）、事件签名/去重/乱序 |
| L3 沙箱 | 支付宝沙箱 | 沙箱网关 + 沙箱版支付宝 App（§5.1） | ❌ 阻塞 B4/B5 | 支付宝参数、签名、下单/查单/退款流程 |
| L4 真金小额 | 生产商户号 | 0.01 元支付 + 立即退款（§4、§5.4） | ❌ 阻塞 B1~B3 | 真实回调、真实退款、真实账单 |
| L5 验收 | 生产 | 01 §4.4 C-01~C-30、§4.5 D-01~D-15 | ❌ 阻塞 B1~B6 | 上线判据 |

L1 用例清单（`PaymentFlowIntegrationTest`，当前 `Tests run: 7, Failures: 0, Errors: 0`）：

| 用例 | 方法名 | 验证意图 |
| --- | --- | --- |
| A-1 | `mockPaymentEndToEndPublishesEvent` | H5 下单 → PAID → `payment.succeeded` 投递到接收端 → 刷新查询 `stale=false`、`paidAmount` 正确 |
| A-2 | `duplicateCallbackIsIdempotent` | 同一回调投递 3 次 → 幂等记录 1 条、outbox `payment.succeeded` 1 条 |
| A-3 | `paidAfterCloseProducesAbnormalAndKeepsClosed` | 关单后到账 → 产生 `payment.abnormal`，订单仍 `CLOSED`（不跳变） |
| A-4 | `forgedCallbackIsRejected` | 伪造 `Wechatpay-Signature` → 非 2xx、订单不变、落 `REJECTED` 记录 |
| A-5 | `amountMismatchCallbackIsRejected` | 回调金额与订单不符 → `payment.abnormal`、订单保持 `PAYING` |
| A-6 | `partialRefundsAccumulateAndIdempotentRetry` | 部分退款累计 → 同退款号幂等 → 超退 `20006` → 退完转 `REFUNDED` |
| A-7 | `reconFindsChannelOnlyDifference` | 渠道有本地无 → 对账识别 `CHANNEL_ONLY` |

---

## 2. 通用准备（所有端共用）

### 2.1 启动服务

```powershell
# 干净库（可选）：删除 H2 文件库，避免历史数据干扰
Remove-Item -Recurse -Force e:\rilapay\backend\data -ErrorAction SilentlyContinue

cd e:\rilapay\backend
mvn -B -DskipTests package
$env:RILAPAY_CHANNEL_MODE = "mock"   # mock 阶段强制 mock；真实阶段改 auto
$env:SERVER_PORT = "8080"
java -jar target\rilapay-backend-0.1.0.jar
```

启动日志需确认两行：`================ Rilapay 渠道运行模式 ================`（模式与原因）与 `Tomcat started on port 8080`。

### 2.2 每个用例开始前确认三处"模式证据"

| 证据 | 命令/位置 | 期望 |
| --- | --- | --- |
| 启动日志 | 控制台 | 该渠道 `mode=MOCK/REAL`、`reason` 与预期一致 |
| 接口 | `GET http://127.0.0.1:8080/demo/channel-status` | `mode`、`missingConfig`、`message` |
| 响应头 | 任意 `/v1/*` 响应 | `X-Channel-Mode: WECHAT=MOCK,ALIPAY=MOCK` |

> 若三者不一致（例如日志说 REAL 但订单 `channelMode=MOCK`），立刻停止测试并排查，不要继续累积数据。

### 2.3 PowerShell 调用模板（`/v1/*` 必带时间戳与 nonce）

```powershell
function Api {
  param([string]$Method, [string]$Path, [string]$BodyFile)
  $ts    = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
  $nonce = [guid]::NewGuid().ToString('N').Substring(0,16)
  $args  = @('-s','-X',$Method,"http://127.0.0.1:8080$Path",
             '-H',"X-Timestamp: $ts",'-H',"X-Nonce: $nonce",
             '-H',"X-Request-Id: $([guid]::NewGuid().ToString())")
  if ($BodyFile) { $args += @('-H','Content-Type: application/json; charset=utf-8','--data-binary',"@$BodyFile") }
  & curl.exe @args
}

# 下单示例：先写 body 文件，规避 PowerShell 引号问题
@'
{"outTradeNo":"TEST20261212001","channel":"WECHAT","scene":"H5","amount":1,
 "currency":"CNY","subject":"Rilapay 测试","clientIp":"203.0.113.10"}
'@ | Set-Content -Encoding UTF8 e:\rilapay\backend\body.json
Api POST "/v1/payments" "e:\rilapay\backend\body.json"
```

注意：

- **PowerShell 插值陷阱**：`"http://.../v1/payments/$no?refresh=true"` 会被解析成变量 `$no?refresh`，导致路径变成 `/v1/payments/=true`、返回 `20001 订单不存在: =true`。拼 URL 时一律用 `${no}`：
  ```powershell
  Api GET "/v1/payments/${no}?refresh=true"
  ```
- 所有 `/v1/*` 接口（含 GET）都要求 `X-Timestamp`（秒，±300s）与 `X-Nonce`（300s 内不可重复），缺失返回 `40001`（HTTP 401）。
- `Idempotency-Key` 可选；同一键配不同请求体会被拒（`10001`）。
- `/v1/notify/*`、`/demo/*`、`/mock/*`、`/api/qr.png` 不参与上述校验。
- 内置页面（`h5.html`/`pc.html`/`demo.html`）已在 `app.js` 里自动注入这些头。

### 2.4 证据留存（每条用例都要有）

| 项 | 内容 |
| --- | --- |
| 基础 | 用例号、时间（含时区）、环境（mock/沙箱/生产）、渠道、场景、金额 |
| 业务号 | `outTradeNo`、`outRefundNo`、`channelTradeNo`、`taskId` |
| 链路 | `requestId`、`traceId`（响应包络中回显） |
| 截图 | 收银台/扫码页、成功页、看板对应行 |
| 日志 | 关键片段（下单、回调验签结果、状态迁移、事件投递结果） |
| 资金 | 渠道账单行、退款到账截图、结算单 |
| 结论 | PASS / FAIL / BLOCKED + 失败原因（统一错误码 + 渠道原始码） |

建议目录：`E:\rilapay\test-evidence\{yyyyMMdd}\{用例号}\`（不提交到仓库）。

### 2.5 调试与观察接口（非 02 契约，勿写入客户端）

| 接口 | 用途 |
| --- | --- |
| `GET /demo/channel-status` | 渠道模式 + 缺失配置清单 |
| `GET /demo/orders` | 最近订单（含 `channelMode`、`paidAmount`、`refundedAmount`） |
| `GET /demo/refunds` | 最近退款单（含 `attemptCount`、渠道退款号） |
| `GET /demo/notifies` | 回调记录与幂等表（`verifyResult`、`processStatus`、`note`） |
| `GET /demo/events` | outbox 明细 + 内置接收端统计（收到的/重复/乱序/拒绝） |
| `POST /demo/event-sink` | 内置事件接收端（校验 HMAC、`eventId` 去重、`sequence` 乱序检测） |
| `GET /mock/order?channel=&outTradeNo=` | mock 渠道侧订单状态 |
| `POST /mock/action` | 驱动 mock 渠道动作（见 §3.2 动作表） |
| `POST /mock/refund-fail?channel=` | 令下一次退款在渠道侧失败 |
| `GET /mock/refunds?channel=&outTradeNo=` | mock 渠道侧退款列表 |
| `GET /api/qr.png?text=&size=` | 服务端生成二维码 PNG |
| `GET/DELETE /demo/mock-ledger?channel=` | 查看/清空 mock 渠道账本 |

---

## 3. mock 全链路验证（现在可执行，无需任何密钥）

前置：服务已启动、`RILAPAY_CHANNEL_MODE=mock`（或零配置 auto 自然回落）、浏览器打开 `http://127.0.0.1:8080/index.html`。

### 3.1 M-00 自检

| 步骤 | 操作 | 预期结果 | 失败排查 |
| --- | --- | --- | --- |
| 1 | `GET /demo/channel-status` | 两渠道 `mode=MOCK`，`missingConfig` 列出真实变量名 | 若为 `REAL`，检查环境变量是否被上一轮脚本带进来 |
| 2 | 打开 `index.html` | 顶部横幅显示"当前渠道模式"，无报错 | 页面 404 → 静态资源未打包；`40001` → 系统时间偏差 > 300s |
| 3 | 打开 `demo.html` | 渠道模式表 2 行、其余表格为空 | 表格空且无刷新 → 看浏览器控制台/`/demo/orders` 是否返回数组 |

### 3.2 M-01 H5 下单 → 支付成功 → 事件投递

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | `h5.html` 选渠道 `WECHAT`、金额 `0.01`、点"创建订单" | 返回 `code=0`，`payment.status=PAYING`，`nextAction=REDIRECT`，`channelParams.h5Url` 指向 `.../mock/cashier.html?...`，`channelMode=MOCK`（页面有 MOCK 标记） |
| 2 | 点"打开收银台" | 进入模拟收银台，展示订单号/金额/渠道 |
| 3 | 点"确认支付（发送回调）" | 收银台提示已投递回调；H5 页 2 秒轮询内变 `PAID`，`paidAmount=1` |
| 4 | 打开 `demo.html` | 订单行 `PAID`；回调记录出现 `eventId=MOCK-EVT-PAY-*`、`verifyResult=PASS`、`processStatus=PROCESSED`；事件投递出现 `payment.succeeded`、`outbox=SUCCESS`、接收端统计 `received=1` |

失败排查：

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 下单返回 `10004` | 浏览器 UA 含 `MicroMessenger`（在微信里打开） | 用外部浏览器，或换 JSAPI 场景 |
| 下单返回 `10001` | 缺 `clientIp`（H5 必填）或 `subject` 含 `<>'"&` | 补齐/清理字段 |
| 收银台打不开 | `RILAPAY_PUBLIC_BASE_URL` 指向手机不可达地址 | 留空用 127.0.0.1，或设成局域网 IP |
| 状态停在 `PAYING` | 回调未送达 | 查 `demo.html` 回调记录；看服务端日志是否有 `微信回调`；确认 mock 自回调端口来自真实监听端口 |
| `verifyResult=FAIL` / `processStatus=REJECTED` | 验签或解密失败（时间戳超窗、平台密钥错配） | 检查系统时间；mock 不需要真实密钥，出现即代码/配置异常 |

### 3.3 M-02 PC 扫码（Native / 当面付）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | `pc.html` 选 `WECHAT`、金额 `0.01`、点"生成收款码" | 显示二维码（内容为 mock 收银台地址）、`channelParams.codeUrl`、`nextAction=QRCODE` |
| 2 | 点"模拟扫码（打开模拟收银台）" → "确认支付" | 二维码旁状态 2 秒内变 `PAID`；`channelTradeNo` 有值 |
| 3 | 换 `ALIPAY` 重复 1~2 | `channelParams.qrCode`，同样能变 `PAID`（支付宝走表单/表单回调路径） |

排查：二维码空白 → `channelParams` 里既无 `codeUrl` 也无 `qrCode`；二维码内容不可达 → `RILAPAY_PUBLIC_BASE_URL` 用了 `127.0.0.1` 却用手机扫（真机必改局域网 IP，见 §6）。

### 3.4 M-03 重复回调幂等（对应 A-2）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 新建一笔 H5 订单 | `PAYING` |
| 2 | 收银台点"连续投递 3 次回调" | 订单 `PAID`；`demo.html` 回调记录中该订单**只有 1 条**（幂等键 `channel:eventId` 唯一索引），其余两次被拦截 |
| 3 | `GET /demo/events` | 该订单 `payment.succeeded` 在 outbox 中**只有 1 条**；接收端 `duplicates` 若 >0 属正常（投递重试也可能重复） |

排查：出现 3 条回调记录 → 幂等唯一索引未生效（检查库是否为最新 schema）；outbox 出现多条成功事件 → 状态机被重复推进。

### 3.5 M-04 关单后到账（乱序，对应 A-3）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 新建一笔 `NATIVE` 订单 | `PAYING` |
| 2 | `pc.html` 点"关闭订单"（或 `POST /v1/payments/{no}/close`） | 返回 `closed=true`，状态 `CLOSED` |
| 3 | 收银台点"关单后补发成功回调" | 订单**保持 `CLOSED`**；`demo.html` 事件里出现 `payment.abnormal`；`/demo/notifies` 有该回调记录且备注标明异常 |

排查：订单被改成 `PAID` → 状态机 `canTransitionTo` 校验被绕过（严重，需立即修复）；没有 `payment.abnormal` → 检查异常事件是否走了独立事务（`EventService.publishIndependent`）。

### 3.6 M-05 伪造回调验签（对应 A-4）

```powershell
# 伪造签名 + 不可解密密文
$body = '{"id":"FORGED-TEST","event_type":"TRANSACTION.SUCCESS","resource_type":"encrypt-resource","resource":{"algorithm":"AEAD_AES_256_GCM","ciphertext":"AAAA","original_type":"transaction","associated_data":"transaction","nonce":"123456789012"}}'
$body | Set-Content -Encoding UTF8 e:\rilapay\backend\forged.json
curl.exe -s -o - -w "`nHTTP=%{http_code}`n" -X POST http://127.0.0.1:8080/v1/notify/wechat `
  -H "Content-Type: application/json" -H "Wechatpay-Signature: Zm9yZ2Vk" `
  -H "Wechatpay-Timestamp: $([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())" `
  -H "Wechatpay-Nonce: forged-nonce" --data-binary "@e:\rilapay\backend\forged.json"
```

预期：`HTTP=400`，响应体 `{"code":"FAIL",...}`；订单状态不变；`/demo/notifies` 出现一条 `verifyResult=FAIL`、`processStatus=REJECTED` 的记录（确实落库了"拒绝"这一事实）。

排查：返回 `HTTP=200` → 回调入口被误包进统一包络（回归缺陷）；返回 `HTTP=500` → 验签实现抛未捕获异常。

### 3.7 M-06 金额篡改（对应 A-5）

| 方式 | 说明 |
| --- | --- |
| 集成测试（推荐） | `amountMismatchCallbackIsRejected` 通过 mock 平台构造 `total=1` 的加密回调，断言产生 `payment.abnormal` 且订单仍 `PAYING` |
| 手工 | 需构造平台格式的 AES-GCM 密文与签名，手工 curl 不可行；请用上条测试或临时改造 mock 平台 |

预期（两种方式一致）：`payment.abnormal` 事件 + 订单不被置为 `PAID` + 回调记录备注金额不符。

### 3.8 M-07 部分退款累计 / 同号幂等 / 超退（对应 A-6）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 下单 `1.00` 元并支付成功 | `PAID`，`paidAmount=100` |
| 2 | 退款 `0.30` 元（`outRefundNo=R...`） | 退款单 `PROCESSING` → 渠道回调后 `SUCCESS`；订单转 `REFUNDING`、`refundedAmount=30` |
| 3 | 用**同一** `outRefundNo` 再提交 `0.30` | `code=0`，返回既有退款单（`SUCCESS`），不新增退款单、不重复退款 |
| 4 | 提交退款 `0.80`（累计 1.10 > 1.00） | `code=20006`（退款金额超限），渠道无请求 |
| 5 | 提交退款 `0.70`（累计 1.00） | `SUCCESS`，订单 `REFUNDED`，`refundedAmount=100` |

排查：`refundedAmount` 与实际不符 → 累计重算逻辑（`recalculateOrder`）问题；超退未被拒 → 校验顺序错（必须先本地校验再调渠道）。

### 3.9 M-08 退款失败与同号重试

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | `POST /mock/refund-fail?channel=WECHAT` | 返回"下一次退款将模拟渠道失败" |
| 2 | 对已支付订单发起退款 | 退款单 `FAIL`（`attemptCount=1`）；订单回到 `PAID`（失败金额不计入 `refundedAmount`）；`demo.html` 有 `refund.failed` 事件 |
| 3 | `POST /v1/refunds/{outRefundNo}/retry` | 复用同一 `outRefundNo` 重试，成功后 `SUCCESS`、订单按累计金额回到 `REFUNDING`/`REFUNDED` |
| 4 | 连续重试超过 3 次 | 返回失败并提示超出重试上限（防止无限重试） |

排查：重试生成了新退款单 → 违反"同号重发"（02 §2.7）；渠道侧出现两笔退款 → 严重，需核对渠道账单。

### 3.10 M-09 掉单与对账差异（对应 A-7）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 启动时设 `RILAPAY_COMPENSATION_ENABLED=false`（否则补偿任务会自动纠正，见下方注意） | 补偿/超时关单任务不跑 |
| 2 | 新建订单 → 收银台点"支付成功但不发回调" | 本地仍 `PAYING`，mock 账本已 `SUCCESS` |
| 3 | `demo.html` 对账卡：账单日期选**今天**、渠道 `WECHAT`、点"发起对账" | 任务 `SUCCESS`；`channelCount ≥ 1`、`localCount` 少于渠道、`diffCount ≥ 1` |
| 4 | 查看差异表 | 该订单为 `CHANNEL_ONLY`，`channelAmount` 有值、`localAmount=0` |
| 5 | `GET /v1/statements/{today}?channel=WECHAT` | 返回 `fileUrl`、`urlExpireAt`（1 小时后）、`checksum`、`recordCount`、`totalAmount` |
| 6 | `GET /v1/statements/{today}/download?channel=WECHAT` | 下载 CSV：微信格式含汇总行；支付宝格式含 `#` 注释行 |

注意：`RILAPAY_COMPENSATION_ENABLED` 默认 `true`，补偿任务在启动 20s 后每 60s 扫描，会把"渠道已支付但本地 PAYING 且已超 `paying-timeout-seconds=120`"的订单主动查成 `PAID`。因此：

- 要**观察对账差异**：先关闭补偿，或在对账前尽快完成步骤 3（本地仍 `PAYING` 时对账）。
- 要**观察补偿纠单**：保持补偿开启，等待 20~140s，日志出现 `补偿查单纠正状态 ... -> PAID`，且补发 `payment.succeeded`。

mock 对账允许"当天"，真实渠道仍要求 T-1（`billDate` 晚于昨天返回 `60001`）。

### 3.11 M-10 关单、超时与同步查单

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 新建订单 → `POST /v1/payments/{no}/close` | `closed=true`，状态 `CLOSED`，产生 `payment.closed` |
| 2 | 再次 close | `closed=true`（幂等，不报错） |
| 3 | 对已支付订单 close | `20002`（状态不允许） |
| 4 | 渠道侧已支付但本地 `PAYING` → `POST /v1/payments/{no}/sync` | `changed=true`，`previousStatus=PAYING`，补发 `payment.succeeded` |
| 5 | 等待 `expireAt`（默认 15 分钟）后补偿任务 | 日志 `超时关单 outTradeNo=...`，订单 `CLOSED` |

---

## 4. 微信支付真实测试（真金小额）

### 4.0 前置（阻塞 B1~B3，缺一不可）

| 检查项 | 判定方法 | 不满足的现象 |
| --- | --- | --- |
| 商户号 + APIv3 密钥 + 证书私钥 + 平台公钥（或平台证书） | `/demo/channel-status` 的 WECHAT `missingConfig` 为空且 `mode=REAL` | 一直 `MOCK` |
| 商户号已绑定对应 AppID | 商户平台 → 经营场景管理 显示已绑定 | `APPID_MCHID_NOT_MATCH`（`30001/30004`） |
| 产品权限已开通（H5 / Native / JSAPI / APP） | 商户平台 → 产品中心 状态为"已开通" | `30004` 渠道未开通该产品 |
| 回调地址公网 HTTPS 可达 | 手机 4G 网络 `curl https://.../v1/notify/wechat`（返回 405/400 说明可达） | 支付后状态永不更新（回调到不了） |
| 域名资质 | H5 支付域名、Native 支付目录、JSAPI 授权目录、网页授权域名均已配置 | 下单报"域名不合法/Referer 校验失败" |

### 4.1 WX-H5 微信 H5 支付

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | **外部浏览器**（Safari/Chrome，非微信内置）打开 `https://{已备案域名}/h5.html` | 顶部显示 `当前渠道模式：WECHAT=REAL` |
| 2 | 下单：`scene=H5`、`amount=1`、`clientIp=真实公网出口 IP` | `code=0`，`nextAction=REDIRECT`，`channelParams.h5Url` 为 `https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?...` 或 `open.weixin.qq.com` 域名 |
| 3 | 点击跳转，完成 0.01 元支付 | 收银台显示支付成功，回跳 `returnUrl`（回跳参数**不作为**支付依据） |
| 4 | 观察服务端 | `POST /v1/notify/wechat` 收到 `TRANSACTION.SUCCESS`，验签解密通过，订单 `PAYING → PAID`，`paidAmount=1`，`channelTradeNo` 有值 |
| 5 | `GET /v1/payments/{no}?refresh=true` | `status=PAID`，`stale=false` |
| 6 | `demo.html` / 业务方接收端 | 收到 `payment.succeeded`（`eventId` 唯一、`sequence` 递增） |

失败排查：

| 现象 / 错误码 | 原因 | 处理 |
| --- | --- | --- |
| `10004` | 在微信内置浏览器发起 H5 | 必须用外部浏览器；微信内改用 `scene=JSAPI` |
| `10001` | 缺 `clientIp` | H5 场景必填，且要是用户真实公网 IP（不要填内网 IP） |
| `30001` + 渠道码 `APPID_MCHID_NOT_MATCH` | AppID 与商户号未绑定 / 用了错误类型的 AppID | 商户平台重新绑定，检查 `WECHAT_APP_ID_H5` |
| `30001` + "域名不合法" / "referer" | H5 支付域名未配置或与发起页域名不一致 | 商户平台 → H5 支付 → 支付域名（须备案、无路径） |
| `30002` | 商户私钥/证书序列号错、平台公钥过期 | 重下 `apiclient_key.pem`，核对证书序列号；更新平台公钥 |
| `30003` | 渠道超时（结果未知） | **先 P2 查询**，禁止直接重发下单 |
| `40002` | 风控拦截（测试金额过小/账号异常/异地） | 换真实场景说明、联系平台；不要反复重试放大风控 |

### 4.2 WX-JSAPI 微信 JSAPI 支付

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 服务号内（或同 AppID 的 H5 授权页）获取用户 `openId` | 拿到 OpenID，属于 `WECHAT_APP_ID_JSAPI` |
| 2 | 下单 `scene=JSAPI`、带 `openId`、`appId`（可省略，服务端按场景取默认） | `nextAction=SDK`，`channelParams` 含 `appId/timeStamp/nonceStr/package/signType/paySign` |
| 3 | 前端 `WeixinJSBridge.invoke('getBrandWCPayRequest', channelParams)` | 拉起微信支付面板，支付 0.01 元成功 |
| 4 | 回调与查询 | 同 4.1 步骤 4~6 |

失败排查：`30005`（`openId` 缺失或不属于该 AppID）、`wx.config` 报 `invalid signature`（JS 接口安全域名/授权目录未配）、`package` 为空（`prepay_id` 未生成，看下单响应 `code`）。

### 4.3 WX-APP 微信 APP 支付

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 用 `WECHAT_APP_ID_APP` 对应的安装包（包名 + 签名 MD5 与开放平台一致）测试 | `POST /v1/payments`（`scene=APP`）返回 `partnerId/prepayId/package/nonceStr/timeStamp/sign` |
| 2 | App 调 `IWXAPI.sendReq(PayReq)` | 拉起微信支付，支付 0.01 元 |
| 3 | 微信返回商户 App | `WXPayEntryActivity` 收到回调（**只表示已返回**），随后 `GET /v1/payments/{no}?refresh=true` |
| 4 | 服务端 | 收到支付回调，订单 `PAID`；事件投递成功 |

失败排查：`sendReq=false`（未注册 AppID / 未安装微信 / 包可见性问题）、`errCode=-1`（签名或包名与开放平台不一致，最常见）、`errCode=-2`（用户取消，订单应保持 `PAYING` 或按 P3 关单）。

### 4.4 WX-NATIVE PC 扫码

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | PC 浏览器打开 `https://{域名}/pc.html`，选 `WECHAT`，金额 `0.01` | `nextAction=QRCODE`，`channelParams.codeUrl` 形如 `weixin://wxpay/bizpayurl?pr=xxx` |
| 2 | 页面渲染二维码（服务端 `/api/qr.png` 生成） | 二维码内容 = `codeUrl` |
| 3 | 手机微信扫码并支付 0.01 元 | PC 页 2 秒轮询 → `PAID`；`channelTradeNo` 有值；`paidAt` 为 +08:00 时间 |
| 4 | `demo.html` | `payment.succeeded` 已投递 |

失败排查：扫码提示"当前域名未配置/商户号未开通 Native"（商户平台 → Native 支付配置）、二维码过期（`expireAt` 到期，补偿任务会关单，需重新下单）、二维码内容为空（`codeUrl` 未返回，看下单 `code`）。

### 4.5 WX-退款（真金立即退）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 对刚支付的 `0.01` 元订单发起**全额**退款 | 退款单 `PROCESSING`，订单 `PAID → REFUNDING` |
| 2 | 等渠道退款通知（`REFUND.SUCCESS`） | 退款单 `SUCCESS`，`channelRefundNo` 有值；订单 `REFUNDED`，`refundedAmount=1` |
| 3 | `GET /v1/refunds/{outRefundNo}?refresh=true` | `status=SUCCESS`（通知丢失时该查询可纠正） |
| 4 | 用同一 `outRefundNo` 重发 | 幂等返回既有结果，渠道不重复退款 |
| 5 | 对 1.00 元订单做部分退款两次（0.30 + 0.70） | 累计正确，最后 `REFUNDED`；若累计超额返回 `20006` |

失败排查：

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `30001` + `NOT_ENOUGH` | 商户可用余额不足（测试刚支付就退，存在结算时差） | 稍后重试或充入备用金；不要改成"假成功" |
| `30001` + `INVALID_REQUEST`（"退款金额大于可退金额"） | 累计退款超过实收 | 校验 `paidAmount - refundedAmount` |
| 退款一直 `PROCESSING` | 退款通知未到 | 用 P6 `refresh=true` 主动查；查回调地址可达性 |
| 退款 `FAIL` 后订单卡住 | 未走重试 | 调 P7 同号重试；仍失败则人工核对渠道账单 |

### 4.6 WX-对账（T-1）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 次日 09:00 后，`POST /v1/recons`，`billDate=昨天`、`channel=WECHAT`、`billType=TRADE` | 任务 `RUNNING → SUCCESS`，`channelCount`/`localCount`/`matchedCount`/`diffCount` 与预期一致 |
| 2 | `GET /v1/recons/{taskId}` | 汇总金额 `channelAmount == localAmount`（在有差异时能看出差额） |
| 3 | `GET /v1/statements/{昨天}?channel=WECHAT` → `download` | 下载 CSV，笔数与金额和商户平台账单一致；`checksum` 记录归档 |
| 4 | 人为制造差异（可选） | 通过 mock 的"不发回调"无法在真实渠道复现；真实渠道可用"本地库手工删单"或专门测试订单，确认差异被分类为 `LOCAL_ONLY`/`CHANNEL_ONLY` |

失败排查：`60001` 账单尚未生成（调用太早或账期错）、`60002` 下载/解析失败（查日志中 SDK 返回的原始错误，常见为证书或账单类型不支持）、`20001` 任务已存在且未 `force`（加 `force=true` 重跑）。

---

## 5. 支付宝真实测试

### 5.1 沙箱（阻塞 B4/B5，但可先行）

| 项 | 操作 |
| --- | --- |
| 网关 | `ALIPAY_GATEWAY_URL=https://openapi-sandbox.dl.alipaydev.com/gateway.do`，`ALIPAY_SANDBOX=true` |
| 密钥 | 沙箱应用详情页的 APPID + 沙箱应用私钥 + **沙箱支付宝公钥**（与生产密钥严格隔离） |
| 买家 | 沙箱账号页提供的买家账号，用**沙箱版支付宝 App** 登录扫码 |
| 回调 | 沙箱投递不到你的内网；需公网可访问地址或用内网穿透。收不到通知时用 P2/P6 `refresh=true` 兜底 |
| 产品 | 沙箱通常无需签约即可调试部分产品；实际可用性以沙箱控制台为准 |

沙箱用例：

| 编号 | 用例 | 预期结果 | 沙箱局限 |
| --- | --- | --- | --- |
| S-1 | `scene=NATIVE` 当面付下单 | 返回 `qrCode`，沙箱 App 扫码后支付成功，回调/查单转 `PAID` | 沙箱钱包余额有限，需在沙箱控制台充值 |
| S-2 | `scene=H5` 手机网站支付 | 返回 `formHtml` 或 `redirectUrl`，沙箱 H5 收银台可完成支付 | 沙箱 H5 页面偶发不可用；建议以 NATIVE 为主 |
| S-3 | `scene=APP` | 返回 `orderStr`，沙箱 App 拉起支付 | 需要沙箱版 App，且 bundle/包名与沙箱应用一致 |
| S-4 | 退款 / 部分退款 | 退款单 `SUCCESS`，订单 `REFUNDING/REFUNDED` | 沙箱到账为虚拟资金，无真实银行链路 |
| S-5 | 对账 | 沙箱账单接口常无数据或不开放 | **沙箱不能验证对账**，必须生产环境验证 |

沙箱与生产的差异（务必在验收文档中声明）：

| 维度 | 沙箱 | 生产 |
| --- | --- | --- |
| 支付方式 | 通常仅余额 | 余额/银行卡/花呗等 |
| 风控与限额 | 规则松 | 规则严，可能触发 `40002` 类拦截 |
| 产品签约 | 常可跳过 | 必须签约生效 |
| 错误码 | 部分与生产不同 | 权威 |
| 账单/对账 | 不全 | 完整 |

### 5.2 支付宝生产小额（签约后）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 切生产：`ALIPAY_GATEWAY_URL` 生产网关、`ALIPAY_SANDBOX=false`、生产 APPID/密钥 | `/demo/channel-status` 的 ALIPAY `mode=REAL`、`missingConfig` 为空 |
| 2 | `pc.html` 选 `ALIPAY`、0.01 元、生成收款码 | `channelParams.qrCode`（当面付）或 `formHtml`（手机网站支付），二维码可被支付宝 App 识别 |
| 3 | 手机支付宝扫码支付 0.01 元 | 服务端收到 `notify`（`trade_status=TRADE_SUCCESS`），订单 `PAID`，`paidAmount=1`（元→分转换正确） |
| 4 | 退款 0.01 元 | 退款单 `SUCCESS`，订单 `REFUNDED` |
| 5 | 次日对账 | `POST /v1/recons`（`billDate=昨天`、`channel=ALIPAY`），差异 0 或已闭环 |

失败排查：

| 现象 / 渠道码 | 原因 | 处理 |
| --- | --- | --- |
| `isv.invalid-app-id` / `30004` | APPID 与密钥不匹配、应用未上线、产品未签约 | 控制台核对应用状态与产品签约 |
| `isv.insufficient-isv-permissions` | 应用未签约该产品 | 产品中心签约并等待生效 |
| 验签失败（回调被拒） | 用了**应用公钥**当支付宝公钥，或密钥与当前环境不匹配 | 换成"支付宝公钥"；沙箱/生产密钥分离 |
| `ACQ.TRADE_NOT_EXIST` | 查询/退款用了错误的订单号或环境 | 核对 `outTradeNo` 与环境网关 |
| 金额对不上 | `total_amount` 是**元**字符串，需定点转分后比较 | 只信适配层转换结果；禁止字符串直接比较 |
| 收不到通知 | `ALIPAY_NOTIFY_URL` 不可公网访问，或应答不是纯文本 `success` | 检查地址；回调必须返回 `success`（本实现已处理） |

---

## 6. 端与浏览器矩阵（H5 / PC 扫码的限制）

| 端 / 环境 | 场景 | 可用性 | 说明 |
| --- | --- | --- | --- |
| iOS Safari / Android Chrome（外部浏览器） | 微信 H5 | ✅ | 必须传真实 `clientIp`；域名须已备案并在商户平台配置 |
| 微信内置浏览器 | 微信 H5 | ❌ 返回 `10004` | 必须改用 JSAPI（服务号） |
| 微信内置浏览器 | 支付宝手机网站支付 | ❌ | 支付宝在微信内被限制，需引导外部浏览器 |
| 支付宝 App 内置浏览器 | 微信 H5 | ❌ | 同上，跨端互斥 |
| PC Chrome / Edge | 微信 Native 扫码 | ✅ | 手机微信扫码；需配置 Native 支付域名 |
| PC Chrome / Edge | 支付宝当面付 | ✅ | 手机支付宝扫码 |
| PC 浏览器 | 支付宝电脑网站支付 | ⚠️ 未实现（一期未接入 `alipay.trade.page.pay`） | 需签约后另行接入，当前用当面付替代 |
| 手机（局域网）访问本机服务 | mock 收银台 / H5 页面 | ✅ 需配置 | 必须设 `RILAPAY_PUBLIC_BASE_URL=http://{电脑IP}:8080`，且防火墙放行；mock 回调仍走本机端口 |
| 手机 4G 访问本机服务 | 任何真实回调 | ❌ | 必须公网 HTTPS（内网穿透或正式域名） |

---

## 7. 对账与资金核对（真实渠道）

| 步骤 | 操作 | 预期结果 |
| --- | --- | --- |
| 1 | 确认账期：真实渠道只能对 T-1 及更早（当日返回 `60001`） | `POST /v1/recons` 返回 `code=0` 且 `status=RUNNING/SUCCESS` |
| 2 | 汇总核对 | `channelCount` 与账单明细数一致（汇总行/注释行已剔除）；`channelAmount == localAmount` |
| 3 | 逐笔核对 | `matchedCount + diffCount == channelCount`（差异按 5 类分类：`LOCAL_ONLY`/`CHANNEL_ONLY`/`AMOUNT_MISMATCH`/`REFUND_MISMATCH`/`STATUS_MISMATCH`） |
| 4 | 账单归档 | `GET /v1/statements/{billDate}?channel=` 记录 `checksum`、`recordCount`、`totalAmount`、`refundAmount`；`download` 保存 CSV |
| 5 | 资金核对 | 退款金额与渠道退款明细一致；结算金额与费率按 01 §3.3 W9 口径核对（**费率不是固定 0.6%**） |
| 6 | 差异处置 | 差异必须有 `handleStatus` 与 `handleRemark` 留痕；当前实现**只提供差异查询，没有处置写接口**（见 §9 缺口 G-4），处置需在数据库层或后续版本补接口 |

---

## 8. 异常与故障演练对照（01 §4.5）

| 编号 | 演练项 | 本系统注入方式 | 观察点 | 当前状态 |
| --- | --- | --- | --- | --- |
| D-01 | 回调完全丢失 | mock：收银台"支付成功但不发回调"；真实：临时改错回调地址 | 补偿任务 `补偿查单纠正状态 ... -> PAID` | ✅ mock 可做 |
| D-02 | 回调延迟 30 分钟 | mock：调大 `MOCK_NOTIFY_DELAY_MS` | 幂等与状态机不重复入账 | ✅ mock 可做 |
| D-03 | 回调重复 10 次 | mock：收银台"连续投递 3 次回调"（可循环点击） | 幂等表仅 1 条 | ✅ |
| D-04 | 回调乱序（先退款后支付） | mock：先退款再补发支付成功回调 | 状态不跳变，最终状态正确 | ✅（A-3 已覆盖关单后到账） |
| D-05 | 签名被篡改 | §3.6 伪造回调 | `400 + FAIL`，订单不变，落 `verifyResult=FAIL / processStatus=REJECTED` | ✅ |
| D-06 | 金额被篡改 | 集成测试 A-5 | `payment.abnormal` + 不入账 | ✅ |
| D-07 | 渠道持续 5xx | **未实现熔断/降级**（见 §9 G-2/G-3） | — | ❌ 待实现 |
| D-08 | 渠道读超时 | mock：调大 `MOCK_LATENCY_MS` 超过读超时 | 返回 `30003`，随后查单纠正，无重复扣款 | ⚠️ 部分（无熔断） |
| D-09 | 下单后杀进程 | 不完成支付，等 `expireAt` | 补偿任务超时关单 `CLOSED` | ✅ |
| D-10 | 关单与支付竞态 | mock：关单后补发成功回调（§3.5） | `payment.abnormal`，保持 `CLOSED`，人工处置 | ✅ |
| D-11 | 退款首次失败 | `POST /mock/refund-fail` + P7 重试（§3.9） | 同号重试，只退一次 | ✅ |
| D-12 | 对账差异 | mock：不发回调 + 当天对账（§3.10） | 分类正确、差异落库 | ✅ |
| D-13 | 账单文件损坏 | 需改造 mock 账单内容 | 任务失败可重跑，不产生脏数据 | ⚠️ 需构造 |
| D-14 | 证书过期 | 真实渠道：使用过期/错误证书 | `30002` + 告警，已支付订单查询不受影响 | ❌ 需真实渠道 |
| D-15 | 回调峰值 500 QPS | 压测工具 | 无丢失/重复，应答在时限内 | ❌ 未做（无限流，见 G-3） |

---

## 9. 与 02 契约的差异与实现缺口登记

### 9.1 实现侧增量（需同步进 02 文档的"新增项"）

| # | 差异项 | 位置 | 说明 | 兼容性 |
| --- | --- | --- | --- | --- |
| D-1 | `payment.channelMode`（`MOCK`/`REAL`） | P1/P2/P4 响应的 `payment` 对象 | 明确告知调用方该笔是否走了模拟渠道，防止"假成功"被误判 | 新增可选字段，客户端可忽略 |
| D-2 | 响应头 `X-Channel-Mode` | 所有 `/v1/*` 响应 | 形如 `WECHAT=MOCK,ALIPAY=MOCK` | 新增头，向后兼容 |
| D-3 | `channelParams._cashierUrl` | 仅 mock 的 `channelParams` | mock 收银台地址，便于联调；REAL 模式不出现 | 仅 mock |
| D-4 | 非契约接口 | `/demo/*`、`/mock/*`、`/api/qr.png` | 演示/联调辅助与二维码生成，不属于对外契约 | 不得被客户端依赖 |
| D-5 | 内置事件接收端 | `POST /demo/event-sink` | 校验 HMAC（`X-Event-Id/Type/Timestamp/Signature`）、`eventId` 去重、`sequence` 乱序计数 | 仅演示 |
| D-6 | mock 允许当天对账 | `POST /v1/recons` | mock 渠道 `billDate` 可为当天；REAL 严格 T-1 | 仅 mock 放宽 |
| D-7 | 支付宝回调失败状态码 | `/v1/notify/alipay` | 实现返回 **400/500 + 纯文本 `fail`**；02 §2.9 表格写的是"200 + fail" | 平台对非 `success` 内容一律重试，行为等价；建议 02 升版统一 |
| D-8 | 拒绝类回调也落库 | `notify_event` | 验签失败的记录 `verifyResult=REJECTED` 留痕（02 只要求拒绝+告警，未禁止留痕） | 增强可追溯性 |

### 9.2 实现缺口（**上线前必须补齐或明确接受**）

| # | 缺口 | 影响 | 建议 |
| --- | --- | --- | --- |
| G-1 | 请求签名默认关闭，且 `X-Signature` 仅在 `RILAPAY_API_SIGNATURE_ENABLED=true` 时校验 | 02 §1.2 要求 `X-Signature` 必填、§1.7 定义签名串 | 上线前置 `true` 并配置调用方公钥；否则接口无调用方身份校验 |
| G-2 | 未实现熔断/降级与渠道开关 | D-07、01 §4.6"渠道级支付开关"、C-27 | 补渠道级开关与失败率熔断；`capability` 反映 `available=false` |
| G-3 | 未实现限流 | 02 §2.0 各接口 QPS、`40003` 实际不会出现 | 网关层（Nginx/APISIX）限流，或在过滤器内实现 |
| G-4 | 对账差异无处置写接口 | 02 §2.12 有 `handleStatus`/`handleRemark` 字段，但无更新入口 | 增加内部接口或后台页面；否则差异只能改库 |
| G-5 | `Idempotency-Key` 仅做"同键同体"校验 | 02 §1.2 要求"同键 24h 内返回首次结果"；当前幂等靠 `outTradeNo` 复用，且键缓存在内存（重启丢失） | 生产环境用 Redis/DB 实现 24h 幂等结果缓存 |
| G-6 | 事件密钥默认值 `dev-event-secret-change-me` | 生产若忘改，事件可被伪造 | 上线检查项：替换 `RILAPAY_EVENT_SECRET`，并开启时间窗校验（当前接收端只校验签名） |
| G-7 | 支付宝电脑网站支付未接入 | 02 P1 的支付宝 H5 走的是手机网站支付；PC 场景用当面付（`NATIVE`）替代 | 若需要 PC 网页跳转支付，补 `alipay.trade.page.pay` |
| G-8 | 数据存储为 H2 文件库 | 并发与持久化能力有限 | 生产替换为 MySQL/PostgreSQL（`MODE=MySQL` 已兼容大部分语法） |
| G-9 | 回调入口无来源 IP 白名单 | 01 §2.7 要求"仅接受平台来源"；当前任意 IP 均可打 `/v1/notify/*`（仍要过验签，故不能伪造成功，但会被无效流量消耗） | 生产在网关层按渠道出口 IP 白名单或 WAF 规则限制 |
| G-10 | 退款重试上限是"终身 3 次"而非"每日 3 次" | `attemptCount` 只增不减，无日切重置；长期失败单会永久失去重试能力 | 若业务要求按天重置，需增加日切字段；当前按"人工介入后重置"处理 |

> 以上缺口是**已识别的事实**，不阻塞 mock 联调，但会影响 01 §4.6 上线检查与 §4.7 验收；后续修复需同步更新本文与 02 文档。

---

## 10. 验收记录与结论模板

### 10.1 单条用例记录

| 字段 | 填写 |
| --- | --- |
| 用例号 / 名称 | 如 `WX-H5-01 微信 H5 支付成功` |
| 环境 | mock / 支付宝沙箱 / 微信生产 / 支付宝生产 |
| 渠道 + 场景 + 金额 | `WECHAT` + `H5` + `1` 分 |
| 业务号 | `outTradeNo` / `outRefundNo` / `taskId` |
| 请求与响应摘要 | `code`、`status`、`nextAction`、`channelMode` |
| 链路 | `requestId` / `traceId` |
| 日志与截图 | 路径（不提交仓库） |
| 结果 | PASS / FAIL / BLOCKED |
| 失败归因 | 统一错误码 + 渠道原始码 + 结论（代码/配置/资质/资金） |
| 证据 | 渠道账单行 / 退款到账截图 / 结算单 |

### 10.2 汇总结论（对齐 01 §4.7 Definition of Done）

| 判据 | 当前状态 |
| --- | --- |
| C-01~C-30 用例在目标环境通过 | ❌ 仅 mock 覆盖相当于 C-01/C-02/C-05~C-08 的部分语义，真实渠道全部阻塞 |
| 至少 1 轮真金小额全链路（支付→退款→对账）账实相符 | ❌ 阻塞 B1~B6 |
| 连续 3 个自然日 T+1 对账差异为 0 或已闭环 | ❌ 未开始 |
| 回调失败率、查单补偿触发率在阈值内 | ⚠️ 指标可观测（日志/看板），未经真实流量验证 |
| D-01~D-15 演练通过 | ⚠️ mock 覆盖 D-01~D-06、D-09~D-12；D-07/D-15 因缺口 G-2/G-3 未做 |

### 10.3 建议执行顺序（阻塞解除后）

1. 补 B1~B3（微信）→ 跑 §4.1（H5）→ §4.4（Native）→ §4.5（退款）→ 次日 §4.6（对账）。
2. 补 B4/B5（支付宝）→ 先沙箱 §5.1 → 生产 §5.2 → 次日对账。
3. 补 B6（资金）与 B7（权限）→ 按 01 §4.4 全量用例 + §4.5 演练 → 汇总 §10.2。

---

**文档结束 · v0.1 · 真实渠道部分待 08 §7 阻塞项解除后执行**
