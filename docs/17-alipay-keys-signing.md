# 支付宝密钥机制说明：三把密钥如何驱动签名与验签

> 目的：把「应用私钥 / 应用公钥 / 支付宝公钥」三把密钥**各自在哪个环节、对谁签、谁验谁**讲透，可直接整篇贴进其它文档。
> 适用：支付宝 APP 支付（沙箱与生产同构），本项目 `AlipayAdapter` 实现，RSA2。
> 配套：生成/上传/配置清单见 `15-alipay-sandbox-preparation.md` 第 2 节；时序中的位置见 `16-alipay-payment-refund-sequence.md` §1.1.5。
> 本文所有字段名、代码行为均以项目真实代码为准（2026-12-15 核对）。

---

## 1. 三把密钥的角色对照（最容易混的是方向）

| 名称 | 谁持有 | 用途 | 进运行时配置？ |
|---|---|---|---|
| 应用私钥 App Private Key | **我方** | 对发出去的每个请求**签名**（下单/查单/退款/关单） | **是**，`ALIPAY_APP_PRIVATE_KEY[_PATH]` |
| 应用公钥 App Public Key | 由我方私钥导出，**上传给支付宝** | 供**支付宝验证我方签名** | 否，上传后即在平台侧，不进我方代码 |
| 支付宝公钥 Alipay Public Key | **支付宝** | 我方**验证支付宝回调/响应的签名** | **是**，`ALIPAY_PUBLIC_KEY[_PATH]` |

一句话记法：**「我的私钥签出去，他的公钥验回来；他的私钥签回来，我的验用他的公钥」**。
签名永远用**自己这方的私钥**，验签永远用**对方那方的公钥**。私钥绝不外泄，公钥可公开。

> 第三把「支付宝公钥」不是我们自己生成的，是上传应用公钥后由开放平台生成的。
> 配置里 `ALIPAY_PUBLIC_KEY` 填的必须是**支付宝给的公钥**，不是我们上传的应用公钥——这是最常被搞混的一点。

---

## 2. 两个方向的完整流转

```
请求方向（我方 → 支付宝）：
  应用私钥(本地) ──SDK签名──> orderStr / API 请求的 sign 字段
      ──> 支付宝用【我方上传的应用公钥】验签 → 通过才受理

回调/响应方向（支付宝 → 我方）：
  支付宝私钥(平台) ──签名──> 异步通知的 sign 字段 / API 响应签名
      ──> 我方用【配置的支付宝公钥】验签 → 通过才处理业务
```

非对称加密的核心：**私钥签名、公钥验签，二者成对出现**。我方私钥与上传给支付宝的应用公钥匙一对；
支付宝私钥与发给我们的支付宝公钥匙一对。两对密钥互不通用。

---

## 3. 代码里三处使用点

| 使用点 | 代码位置 | 用哪把密钥 | 做什么 |
|---|---|---|---|
| 客户端构造 | `AlipayAdapter` 构造器 `new DefaultAlipayClient(gateway, appId, 私钥, "json", "utf-8", 支付宝公钥, "RSA2")` | **应用私钥** + **支付宝公钥** | 一次注入两把：私钥用于所有请求签名，公钥用于**同步 API 响应验签** |
| 下单签名 | `prepay()` → `client.sdkExecute(request)` | 应用私钥（由上一步客户端持有） | 本地生成 `orderStr`（含 `sign`），**不发网络请求**；钱包拿它拉起收银台 |
| 回调验签 | `parseNotify()` → `AlipaySignature.rsaCheckV1(params, publicKeyText(), "utf-8", "RSA2")` | **支付宝公钥** | 验异步通知签名，失败即 `SIGN_ERROR` 拒绝；验签通过后才进幂等/状态机 |

> 注意 `client.execute()`（查单/退款/关单）这类**同步 API** 的响应验签由 SDK 用构造时注入的
> 支付宝公钥自动完成；而**异步回调**不走 SDK，是我们在 `parseNotify()` 里显式调 `rsaCheckV1` 验签。
> 两条路径都要验签，但一个自动、一个手动。回调验签还会额外核对 `app_id` 与配置一致（`APPID_MISMATCH`）。

---

## 4. 配置值怎么被读成密钥文本（`choose` + `Crypto.readKeyText`）

- `choose(inline, path)`（`AlipayAdapter` 私有方法）：内联值（纯 Base64）非空则用它，否则用文件路径。两类字段都支持「内联」与「路径」两种写法：
  `ALIPAY_APP_PRIVATE_KEY` / `ALIPAY_APP_PRIVATE_KEY_PATH`、`ALIPAY_PUBLIC_KEY` / `ALIPAY_PUBLIC_KEY_PATH`。
- `Crypto.readKeyText(pemOrPath)`：先经私有 `Crypto.read(pemOrPath)` 取原文（含 `BEGIN` 字样 → 当作 PEM 内容原样返回；
  否则若路径指向存在的文件 → 读文件；都不是 → 当作纯 Base64 内容本身），再去掉 `-----BEGIN/END ...-----` 头尾
  与所有空白字符，统一归一化为**纯 Base64 单行**。
  这正是「PEM 文件」和「复制来的 Base64 字符串」能混用的原因。

> 沙箱特别提醒：沙箱的 APPID、应用私钥、支付宝公钥是**一整套配套**的，和生产不能混。
> `ALIPAY_SANDBOX=true` 会把网关切到 `openapi-sandbox.dl.alipaydev.com`；若密钥却是生产的，
> 会报 `isv.invalid-app-id` / `isv.invalid-signature`。改网关开关时，务必确认三件套同属一个环境。

---

## 5. 常见报错与密钥的对应

| 报错 | 密钥层面的根因 |
|---|---|
| `isv.invalid-signature`（下单） | 应用私钥与上传的应用公钥**不是一对**（曾发生过替换私钥后忘换公钥） |
| 回调 `CHANNEL_SIGN_ERROR` | 配置的支付宝公钥填错，或误把**应用公钥**填进了 `ALIPAY_PUBLIC_KEY`（这里要的是支付宝给的公钥） |
| `isv.invalid-app-id` | 沙箱/生产环境串了：网关、APPID、密钥三者不属于同一环境 |
| 回调验签一直失败但下单正常 | 下单用私钥（没问题），验签用公钥（填错）——两个方向用的是不同密钥，别混为一谈 |

---

## 6. 速查口诀

1. **签名用私钥，验签用公钥**——永远如此，不分平台。
2. **自己的私钥配自己上传的公钥，对方的私钥配对方给的公钥**——两对密钥不交叉。
3. **配置里只放两把**：应用私钥（签出去）+ 支付宝公钥（验回来）；应用公钥只上传、不进代码。
4. **环境三件套同生共死**：网关、APPID、密钥必须同属沙箱或同属生产。

> 完整联调步骤见 `13-alipay-sandbox-before-prod.md`；准备工作见 `15-alipay-sandbox-preparation.md`；时序中的位置见 `16-alipay-payment-refund-sequence.md`。
