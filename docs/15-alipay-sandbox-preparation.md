# 支付宝沙箱支付 · 准备工作清单（开发/联调前必备）

> 适用：Rilapay 项目 `ChannelMode.SANDBOX` 支付宝沙箱联调。
> 目标：在不产生真实资金的前提下，把「下单 → 支付 → 异步回调 → PAID → 退款 → 资金明细」全链路跑通。
> 关联文档：`12-alipay-app-pay-android.md`（APP 接入）、`13-alipay-sandbox-before-prod.md`（沙箱坑与上线前必读）、`16-alipay-payment-refund-sequence.md`（支付/退款时序图）、`17-alipay-keys-signing.md`（密钥机制；本文第 2 节讲生成，那份讲运行时原理）。

---

## 0. 一句话先讲清沙箱到底是什么

支付宝沙箱是官方提供的**仿真环境**：接口、签名、异步通知都是**真实**的，走的却是**虚拟资金**，钱不会进对公账户。

- 沙箱网关：`https://openapi-sandbox.dl.alipaydev.com/gateway.do`（生产是 `openapi.alipay.com`）
- 沙箱有一套**独立的 APPID、密钥、买家/卖家账号**，和生产完全隔离，**不能混用**
- 沙箱订单**必须用「支付宝客户端沙箱版」+ 沙箱买家账号**支付；用正式版支付宝付沙箱单必报「访问已超时」

所以准备工作分四大块：**开放平台资料 → 密钥 → 环境配置 → 端侧（手机/控制台）**。下面逐项列清。

---

## 1. 开放平台侧需要准备的资料（去哪里拿）

入口：`https://open.alipay.com` → 用企业/个人开发者账号登录 → 控制台 → **沙箱**（左侧菜单「沙箱」/「沙箱应用」）。

| 序号 | 资料 | 在哪里获取 | 本项目对应配置项 | 是否机密 |
|---|---|---|---|---|
| 1 | 沙箱 APPID | 沙箱应用详情页，`9021...` 开头 | `ALIPAY_APP_ID` | 否 |
| 2 | 沙箱 PID（卖家/商户 UID） | 沙箱应用详情，`2088...` 开头 | `ALIPAY_SELLER_ID`（一般可不填） | 否 |
| 3 | 应用私钥（App Private Key） | **自己生成**（见第 2 节），签名用 | `ALIPAY_APP_PRIVATE_KEY` 或 `..._PATH` | **是，绝不外泄** |
| 4 | 应用公钥（App Public Key） | 由私钥导出，上传到开放平台 | 不进配置，只用于上传 | 否 |
| 5 | 支付宝公钥（Alipay Public Key） | 上传应用公钥后，平台生成，**验签用** | `ALIPAY_PUBLIC_KEY` 或 `..._PATH` | 否 |
| 6 | 沙箱买家账号 | 沙箱页面 →「沙箱账号」→ 买家账号 | 不进配置，手机登录用 | 是（账号+密码+支付密码） |
| 7 | 沙箱卖家账号 | 同页「商家账号」，一般无需登录 | 不进配置 | 是 |
| 8 | 支付宝客户端沙箱版 APK | 沙箱页面 →「沙箱工具」→ 扫码下载 | 不进配置，装到手机 | 否 |
| 9 | 回调地址（Notify URL） | 自己准备，必须公网 HTTPS | `ALIPAY_NOTIFY_URL` | 否 |
| 10 | 网关地址 | 固定为沙箱网关 | `ALIPAY_GATEWAY_URL` + `ALIPAY_SANDBOX=true` | 否 |

> ⚠️ 最容易踩的坑：第 3/4/5 项。
> - **应用私钥**是自己生成的，用来**签名**请求；
> - **应用公钥**是私钥配对的，上传给支付宝；
> - **支付宝公钥**是支付宝给你的，用来**验签**回调。
> 三者搞混会报 `isv.invalid-signature`。配置里 `ALIPAY_PUBLIC_KEY` 填的是**支付宝公钥**，不是应用公钥。

---

## 2. 密钥对生成与上传（RSA2 / PKCS8）

本项目用 **RSA2（SHA256WithRSA）**，要求应用私钥为 **PKCS8** 格式。

```bash
# 1) 生成 2048 位应用私钥（PKCS8）
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 \
  -out alipay_app_private_key.pem

# 2) 由私钥导出应用公钥
openssl pkey -in alipay_app_private_key.pem -pubout \
  -out alipay_app_public_key.pem

# 3) 把应用公钥内容（去掉 BEGIN/END 头尾、去掉换行的纯 Base64）填到开放平台
#    沙箱应用 → 开发设置 → 接口加签方式 → 设置应用公钥（RSA2）
# 4) 平台生成「支付宝公钥」，复制纯 Base64 内容备用
```

放置位置（本地/服务器二选一，推荐文件路径方式）：

```
backend/config/certs/alipay_app_private_key.pem   # 应用私钥，权限 600，勿入 git
backend/config/certs/alipay_public_key.pem         # 支付宝公钥，可入 git
```

配置支持两种写法（项目已兼容纯 Base64 单行 / PEM 文件路径）：
- `ALIPAY_APP_PRIVATE_KEY=<纯Base64单行>` 或 `ALIPAY_APP_PRIVATE_KEY_PATH=config/certs/alipay_app_private_key.pem`
- `ALIPAY_PUBLIC_KEY=<纯Base64单行>` 或 `ALIPAY_PUBLIC_KEY_PATH=config/certs/alipay_public_key.pem`

---

## 3. 环境与服务侧准备

| 项目 | 要求 | 本项目值/说明 |
|---|---|---|
| 后端服务 | 已启动，`/healthz` 返回 200 | 本地 8080 / 线上 `https://rilapay.graddu.com` |
| HTTPS 回调地址 | 公网可访问，支付宝侧能回调到 | `https://rilapay.graddu.com/v1/notify/alipay` |
| 沙箱开关 | 必须打开 | `ALIPAY_SANDBOX=true`（强制走沙箱网关） |
| 渠道模式能力查询 | 返回 `mode=SANDBOX` | `GET /v1/capabilities` |
| 补偿扫描间隔 | 回调丢失时兜底查单 | `RILAPAY_COMPENSATION_INTERVAL_MS=15000`（默认 15s） |
| 熔断阈值 | 网关抖动不再误熔断 | `RILAPAY_CIRCUIT_FAILURE_THRESHOLD=10`（默认 10） |
| 控制台令牌 | 访问 Vue3 运营控制台 | `CONSOLE_ADMIN_TOKEN`，请求头 `X-Console-Token` |

`backend/config/rilapay.env` 沙箱最小配置示例（填你自己的值）：

```ini
ALIPAY_APP_ID=9021xxxxxxxxxxxx
ALIPAY_APP_PRIVATE_KEY_PATH=config/certs/alipay_app_private_key.pem
ALIPAY_PUBLIC_KEY_PATH=config/certs/alipay_public_key.pem
ALIPAY_GATEWAY_URL=https://openapi-sandbox.dl.alipaydev.com/gateway.do
ALIPAY_SANDBOX=true
ALIPAY_NOTIFY_URL=https://rilapay.graddu.com/v1/notify/alipay
CONSOLE_ADMIN_TOKEN=<openssl rand -hex 32 生成>
RILAPAY_COMPENSATION_INTERVAL_MS=15000
RILAPAY_CIRCUIT_FAILURE_THRESHOLD=10
```

> `ALIPAY_GATEWAY_URL` 即使不填，只要 `ALIPAY_SANDBOX=true`，代码也会强制用沙箱网关；填上更直观、便于核对。

---

## 4. 端侧准备（手机 + 控制台）

### 4.1 Android 手机

1. 安装**支付宝客户端沙箱版**（沙箱工具页扫码），版本 ≥ 10.3.90.8030。
   - 实测包名 `com.eg.android.AlipayGphoneRC`，可与正式版共存；装前用 `aapt dump badging xxx.apk` 看包名。
2. 用**沙箱买家账号 + 登录密码**登录（沙箱版只支持账密登录，不支持正式版账号）。
3. 沙箱只支持**余额支付**，确认买家账号余额充足（沙箱页面可充值）。
4. App 端已按服务端 `mode` 自动 `EnvUtils.setEnv(SANDBOX)`，拉起支付前有环境确认弹窗，无需手改开关。

### 4.2 Vue3 运营控制台

1. 浏览器打开 `https://rilapay.graddu.com/console/`。
2. 输入 `CONSOLE_ADMIN_TOKEN` 登录。
3. 支付成功后在「订单管理」→ 订单详情 → **发起退款**；资金流水在「资金明细」查看。

---

## 5. 开跑前的自检清单（逐条打勾）

- [ ] 沙箱 APPID / PID 已从沙箱应用详情取得并填入
- [ ] 应用私钥（PKCS8）已生成，权限 600，未入 git
- [ ] 应用公钥已上传开放平台，加签方式为 RSA2
- [ ] **支付宝公钥**（非应用公钥）已配置，验签能过
- [ ] `ALIPAY_SANDBOX=true`，`GET /v1/capabilities` 返回 ALIPAY `mode=SANDBOX`
- [ ] 回调地址公网 HTTPS 可访问，浏览器能打开
- [ ] 沙箱版支付宝已装、沙箱买家账号已登录、余额充足
- [ ] 控制台令牌已设，能登录 `https://rilapay.graddu.com/console/`
- [ ] 补偿间隔 15s、熔断阈值 10 已生效

自检通过后即可按 `16-alipay-payment-refund-sequence.md` 的时序，用 App 发起 0.10 元支付，
再到控制台完成退款，验证完整闭环。
