# 真实收款上线手册：客户的钱进企业对公账户（v1.0）

> 目标：**真钱**。不走 mock、不走沙箱。客户下单 → 微信/支付宝扣款 → 钱结算进企业对公账户。
> 核实日期：2026-12-15。平台页面会改版，字段名以线上为准。

---

## 0. 先说清楚两个硬门槛

| 门槛 | 为什么绕不过 | 你现在是否具备 |
| --- | --- | --- |
| **企业主体的商户号/应用**（营业执照 + 对公账户） | 微信支付商户号的「结算账户」企业类型强制对公；支付宝企业账号结算到对公银行账户 | ✅ 已有营业执照 + 对公账户 |
| **公网 HTTPS 回调地址**（已备案域名 + 证书） | 两个平台都把「支付结果」POST 到你的 `notify_url`，要求 https、域名可解析、不能带查询参数。`127.0.0.1` 收不到任何回调 | ❓ **这是当前唯一真正的阻塞点** |

没有第 2 项，钱能扣走，但订单永远停在 `PAYING`——只能靠查单补偿兜底，对账、退款、事件全链路都不可信。所以**先解决回调地址，再谈联调**。

---

## 1. 最小闭环：先只开两条扫码链路

真实收款不要一上来就五端全开。第一批只开这两条，它们**不需要网页授权域名、不需要 APP 签名、不需要 JSAPI 授权目录**：

| 链路 | 渠道 | 场景枚举 | 需要的 AppID |
| --- | --- | --- | --- |
| PC 页面出二维码，客户用微信扫 | WECHAT | `NATIVE` | 1 个已认证 AppID（公众号或开放平台应用），且**与商户号完成绑定** |
| PC 页面出二维码，客户用支付宝扫 | ALIPAY | `NATIVE` | 应用 APPID（已绑定商家账号） |

跑通这两条 → 再加 `H5`（手机网页）→ 再加 `APP` → 最后 `JSAPI/小程序`。

---

## 2. 微信支付：从营业执照到能收钱

### 2.1 注册商户号（拿到 `mch_id`）

1. 打开 <https://pay.weixin.qq.com> →「接入微信支付」→ 选择**企业**主体。
2. 用**未注册过**的邮箱注册，主体类型选「企业」。
3. 提交资料：
   - 营业执照（彩色扫描/照片，信息清晰无遮挡）
   - 法人身份证正反面
   - **对公银行账户**信息（开户名必须与营业执照主体名称完全一致）——这就是将来收钱的账户
   - 超级管理员信息（法人或经办人）
4. 微信会向对公账户**打一笔随机小额**做验证（0.01~1 元区间，以页面提示为准），收到后在页面回填金额。
5. 审核通过后拿到 **商户号（`mch_id`，8~10 位数字）**。

> 结算账户 = 对公账户，后续所有收款都会结算到这里。T+1 到账（以商户平台「结算」页面显示为准）。

### 2.2 签约产品（决定你能用哪个 `scene`）

商户平台 →「产品中心」→ 找到并申请：

| 产品 | 对应本项目 scene | 申请时要填的东西 |
| --- | --- | --- |
| **Native 支付** | `NATIVE` | **网站域名（必须已 ICP 备案）**，网站内容说明 |
| H5 支付 | `H5` | H5 域名（已备案）+ 场景说明 |
| APP 支付 | `APP` | 应用包名 + 应用签名（MD5 去掉冒号、小写）|
| JSAPI 支付 | `JSAPI`/`MINI_PROGRAM` | 公众号/小程序 AppID + 支付授权目录 |

**第一批只需申请「Native 支付」。**

### 2.3 拿 AppID 并与商户号绑定（最容易卡住的一步）

微信 Native 下单必须带 `appid`，且该 AppID 必须**已与商户号绑定**，否则下单直接报
`APPID_MCHID_NOT_MATCH`。

二选一：
- **A. 用已有公众号**：公众号（服务号，已微信认证）→ 后台「微信支付」→ 关联商户号 → 商户号侧确认。
- **B. 没有公众号**：<https://open.weixin.qq.com> 创建**网站应用**（需企业认证，300 元/年，需已备案域名）→ 在「管理中心」申请与商户号绑定。

绑定完成后，这个 AppID 填到 `WECHAT_APP_ID_NATIVE`。

### 2.4 拿三样密钥材料（商户平台 → 账户中心 → API 安全）

| 材料 | 位置 | 落到哪个配置项 |
| --- | --- | --- |
| **APIv3 密钥**（32 位） | 「APIv3 密钥」→ 设置。自己定，32 位字母数字。**设置后不可查看，只可重设** | `WECHAT_API_V3_KEY` |
| **商户 API 证书** | 「商户API证书」→ 申请 → 用证书工具生成，得到 `apiclient_key.pem`（私钥）+ `apiclient_cert.pem`（证书） | `WECHAT_MERCHANT_PRIVATE_KEY_PATH` |
| **商户证书序列号** | 同一页面显示，或 `openssl x509 -in apiclient_cert.pem -noout -serial` 取 `serial=` 后面 40 位十六进制 | `WECHAT_MERCHANT_SERIAL_NUMBER` |
| **微信支付公钥 + 公钥ID** | 「微信支付公钥」→ 下载 `pub_key.pem`，页面同时给出 `PUB_KEY_ID_xxxx` | `WECHAT_PLATFORM_PUBLIC_KEY_PATH` / `WECHAT_PLATFORM_PUBLIC_KEY_ID` |

> ⚠️ **只有 2024-10 之前的老商户才有「平台证书」可下载**。新商户一律用**公钥模式**（就是上表最后一行）。
> 本项目若检测到没配公钥、又没有平台证书，会打 WARN 提示你改公钥模式——因为老模式会在初始化时下载证书失败并回落 MOCK，你会误以为通了。

### 2.5 放文件

```
backend/config/certs/
├── apiclient_key.pem          # 商户 API 证书私钥（PKCS8，无密码）
└── wechatpay_pub_key.pem      # 微信支付公钥
```

私钥如果拿到的是 `BEGIN RSA PRIVATE KEY`（PKCS1），必须转：

```bash
openssl pkcs8 -topk8 -inform PEM -in apiclient_key.pem -outform PEM -nocrypt -out apiclient_key_pkcs8.pem
```

---

## 3. 支付宝：从营业执照到能收钱

详细逐步版见 `docs/10-alipay-onboarding-step-by-step.md`，这里只列与"真钱"相关的关键节点。

### 3.1 企业支付宝账号 + 实名

<https://b.alipay.com> 注册企业账号 → 企业实名认证（营业执照、法人证件、受益人证件、**对公银行卡**）。
已认证的企业账号就是将来收款的结算主体，结算到**对公银行账户**。

### 3.2 开放平台创建应用（拿 `app_id`）

<https://openhome.alipay.com/develop/manage> →「创建应用」→ **网页/移动应用** → 填写应用名称、图标 → **绑定商家账号**（就是 3.1 那个企业账号）。

创建后状态是「开发中」，页面给出 16 位 `app_id`。

### 3.3 配置接口加签（拿"支付宝公钥"——最容易搞错的地方）

应用详情 →「开发设置」→「接口加签方式」→ 选 **公钥**：

1. 下载「支付宝密钥生成工具」（Windows），选 **RSA2 / 2048**，生成后得到：
   - `应用私钥`（单行 Base64）
   - `应用公钥`（单行 Base64）
2. 把**应用公钥**填进页面并保存。
3. 保存后页面会显示 **「支付宝公钥」** —— 把它复制出来。**这才是你要配给代码的 `ALIPAY_PUBLIC_KEY_PATH`，不是你自己生成的那个应用公钥。** 用错了必然 `SIGN_ERROR`，且报错信息不会直说。

> 一个 APPID 只能选一种加签方式（公钥 or 公钥证书），选定后不能混用。

### 3.4 把单行 Base64 包装成 PEM 文件（PowerShell 5.1 可直接跑）

```powershell
cd E:\rilapay\backend\config\certs

# 应用私钥 -> alipay_app_private_key.pem
$b64 = (Get-Content .\应用私钥.txt -Raw).Trim() -replace '\s',''
$body = ([regex]::Matches($b64, '.{1,64}') | ForEach-Object { $_.Value }) -join "`n"
Set-Content .\alipay_app_private_key.pem -Value ("-----BEGIN PRIVATE KEY-----`n" + $body + "`n-----END PRIVATE KEY-----`n") -Encoding ascii

# 支付宝公钥 -> alipay_public_key.pem
$b64 = (Get-Content .\支付宝公钥.txt -Raw).Trim() -replace '\s',''
$body = ([regex]::Matches($b64, '.{1,64}') | ForEach-Object { $_.Value }) -join "`n"
Set-Content .\alipay_public_key.pem -Value ("-----BEGIN PUBLIC KEY-----`n" + $body + "`n-----END PUBLIC KEY-----`n") -Encoding ascii
```

### 3.5 应用上线 + 产品签约

1. **提交应用上线**（自研应用必须先上线，否则不能开通收钱产品）。审核要点：应用名称/图标别写"测试"，功能描述要与实际一致。
2. 商家平台 →「产品中心」→ 开通：
   - **当面付**（`alipay.trade.precreate` → 本项目 `NATIVE` 扫码）
   - 手机网站支付（`alipay.trade.wap.pay` → 本项目 `H5`），后续再开
   - APP 支付（`alipay.trade.app.pay` → 本项目 `APP`），后续再开
3. 签约审核通过（约 1 个工作日）后，接口才真正能下单收钱。

### 3.6 沙箱 vs 生产

- **生产**：`ALIPAY_GATEWAY_URL=https://openapi.alipay.com/gateway.do`、`ALIPAY_SANDBOX=false`，用 3.2 的真实 APPID。
- **沙箱**：`ALIPAY_SANDBOX=true`（本项目会自动切到沙箱网关），APPID/密钥必须换成沙箱应用的。**沙箱的钱不是真钱**，只用来验证签名链路。

---

## 4. 公网 HTTPS 回调：三种落地方式

平台要 POST 到 `https://你的域名/v1/notify/wechat`（支付宝同理）。选一种：

### 方案 A（推荐，最稳）：云服务器 + 已备案域名 + Nginx + 免费证书

```nginx
server {
    listen 443 ssl http2;
    server_name pay.your-domain.com;

    ssl_certificate     /etc/letsencrypt/live/pay.your-domain.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/pay.your-domain.com/privkey.pem;

    location / {
        proxy_pass         http://127.0.0.1:8080;
        proxy_set_header   Host              $host;
        proxy_set_header   X-Real-IP         $remote_addr;
        # 关键：项目按 X-Forwarded-For 第一段判来源 IP，缺了这行所有回调都会被当成内网 IP
        proxy_set_header   X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header   X-Forwarded-Proto $scheme;
        proxy_read_timeout 60s;
    }
}
server {
    listen 80;
    server_name pay.your-domain.com;
    return 301 https://$host$request_uri;
}
```

证书：`certbot --nginx -d pay.your-domain.com`。
域名必须**已完成 ICP 备案**（微信签约 Native/H5 时会校验备案信息）。

### 方案 B：直接把 jar 跑在云服务器上（不用 Nginx）

`SERVER_PORT=443` 还需要证书配到 Spring Boot，麻烦。**建议还是方案 A**。

### 方案 C（只用于验证，别用于真实收款）：内网穿透

frp / cpolar / natapp + 自有域名。能用，但穿透域名常被平台风控，且真实收款期间一旦断线就是资金状态不一致。**联调可以，上线不行。**

> 若你手上已有阿里云 ECS，方案 A 落地最快：装 JDK17 + Nginx + certbot，把 jar scp 上去即可，`RILAPAY_PUBLIC_BASE_URL` 填 `https://pay.your-domain.com`。

---

## 5. 代码侧：三条命令走完

```powershell
# 1) 建配置（照着 config\rilapay.env.example 填）
copy backend\config\rilapay.env.example backend\config\rilapay.env

# 2) 自检（只读，不改任何东西；退出码 = FAIL 数量）
powershell -ExecutionPolicy Bypass -File backend\scripts\preflight.ps1

# 3) 全绿后启动（先自检再起，防止带着错误配置去请求平台）
powershell -ExecutionPolicy Bypass -File backend\scripts\run-real.ps1
```

启动成功的判据——日志里必须出现这两行：

```
渠道 WECHAT 使用真实适配器（官方 SDK 直连）
渠道 ALIPAY 使用真实适配器（官方 SDK 直连）
```

如果出现 `存在 MOCK 渠道：不会产生真实资金` → **立刻停下**，用 `/v1/capabilities` 看 `reasonMessage` 缺了什么，或回到自检脚本的 FAIL 列表。带着 MOCK 去"测试真实收款"，会得到一笔假成功，比报错更危险。

核对渠道状态：

```powershell
curl.exe -s http://127.0.0.1:8080/v1/capabilities
```

看 `mode` 必须是 `REAL`，`available` 必须是 `true`。

---

## 6. 验收：1 分钱真钱打到公户

金额用 **1 分**（`amount: 1`，单位是分）。这 1 分钱会真的从你的付款账户扣走并结算进对公账户——这就是"真实"的证据。

### 6.1 微信 Native 扫码

```powershell
curl.exe -s -X POST http://127.0.0.1:8080/v1/payments ^
  -H "Content-Type: application/json" -H "X-Timestamp: 1765728000" -H "X-Nonce: real1" ^
  -d "{\"outTradeNo\":\"RTEST00001\",\"channel\":\"WECHAT\",\"scene\":\"NATIVE\",\"amount\":1,\"currency\":\"CNY\",\"subject\":\"真实收款验证\"}"
```

期望：`nextAction=QRCODE`，`channelParams.codeUrl` 是 `weixin://wxpay/bizpayurl?...`。
也可以直接开 `http://127.0.0.1:8080/pc.html` 下单，页面会用服务端生成的二维码。

用微信扫码支付 0.01 元。

### 6.2 支付宝当面付扫码

```powershell
curl.exe -s -X POST http://127.0.0.1:8080/v1/payments ^
  -H "Content-Type: application/json" -H "X-Timestamp: 1765728001" -H "X-Nonce: real2" ^
  -d "{\"outTradeNo\":\"RTEST00002\",\"channel\":\"ALIPAY\",\"scene\":\"NATIVE\",\"amount\":1,\"currency\":\"CNY\",\"subject\":\"真实收款验证\"}"
```

期望：`nextAction=QRCODE`，`channelParams.qrCode` 是 `https://qr.alipay.com/...`。用支付宝扫码支付 0.01 元。

### 6.3 三处证据必须同时成立

| # | 证据 | 怎么看 |
| --- | --- | --- |
| 1 | 本地订单变 `PAID` | `curl.exe -s "http://127.0.0.1:8080/v1/payments/RTEST00001"` → `status=PAID`，`channelTradeNo` 非空 |
| 2 | 平台后台有同一笔 | 微信商户平台「交易中心」/ 支付宝商家平台「交易」→ 按商户订单号 `RTEST00001` 搜到这笔 0.01 元 |
| 3 | 回调确实到过 | `http://127.0.0.1:8080/demo.html` 看回调记录，`processStatus=PROCESSED` |

**只有第 1 条成立、第 3 条空**：说明回调没进来，是 HTTPS/域名/白名单问题 → 看第 7 节。
**第 1 条也是 `PAYING`**：说明回调没进来且补偿任务还没跑到 → 等 2 分钟再查，`compensation.paying-timeout-seconds=120`。

### 6.4 退款也验一次

```powershell
curl.exe -s -X POST http://127.0.0.1:8080/v1/refunds ^
  -H "Content-Type: application/json" ^
  -d "{\"outRefundNo\":\"RFRTEST00001\",\"outTradeNo\":\"RTEST00001\",\"refundAmount\":1,\"reason\":\"验链路\"}"
```

退款要能在微信/支付宝后台看到「退款成功」，且原路退回原付款账户。

---

## 7. 常见报错 → 真实原因

| 报错/现象 | 真实原因 | 处理 |
| --- | --- | --- |
| `APPID_MCHID_NOT_MATCH` | AppID 与商户号没绑定 | 回 2.3，公众号/开放平台侧发起关联 + 商户号确认 |
| `SIGN_ERROR` / `签名错误`（微信） | 私钥与证书序列号不配对，或用了 PKCS1 私钥 | `openssl x509 -in apiclient_cert.pem -noout -serial` 与 `WECHAT_MERCHANT_SERIAL_NUMBER` 比对；私钥必须是 PKCS8 |
| `SIGN_ERROR`（支付宝） | 配的是**应用公钥**而不是**支付宝公钥** | 回 3.3，去页面复制「支付宝公钥」 |
| `isv.invalid-app-id` | 拿沙箱 APPID 请求了生产网关（或反之） | 检查 `ALIPAY_GATEWAY_URL` 与 `ALIPAY_SANDBOX` 是否配套 |
| `PRODUCT_NOT_SIGNED` / `无权限使用该接口` | 产品没签约或应用没上线 | 回 3.5 |
| 微信回调收不到，`/v1/notify/wechat` 日志空 | https 不可达 / 证书链不完整 / Nginx 没转发 | `curl -X POST https://pay.your-domain.com/v1/notify/wechat -d '{}' -H 'Content-Type: application/json'` 应返回 4xx 而不是连不上 |
| 回调全部 `NOTIFY_IP_REJECTED` | 配了 `RILAPAY_NOTIFY_IP_WHITELIST` 但 Nginx 没传 `X-Forwarded-For` | 补 Nginx 头，或先把白名单留空 |
| 回调 `SIGN_ERROR` 但后台明明有交易 | 平台证书/公钥过期或换了 | 重新下载微信支付公钥，更新 `PUB_KEY_ID_` |
| `ORDER_NOT_EXIST`（查单） | 本地库没有这笔（换了 H2 数据目录） | 确认工作目录是 `backend/`，数据在 `backend/data/rilapay.mv.db` |

---

## 8. 上线前必须改的 5 个默认值

| 配置 | 默认 | 生产必须 |
| --- | --- | --- |
| `RILAPAY_EVENT_SECRET` | `dev-event-secret-change-me` | 换成 `openssl rand -hex 32` |
| `RILAPAY_API_SIGNATURE_ENABLED` | `false` | 调用方接入后开 `true` + 配 `RILAPAY_CLIENT_PUBLIC_KEY` |
| `RILAPAY_NOTIFY_IP_WHITELIST` | 空 | 按平台官方 IP 段收紧 |
| `RILAPAY_CHANNEL_MODE` | `auto` | `real`（配置缺失时立刻 ERROR 暴露，而不是静默回落） |
| `spring.datasource`（H2 文件库） | `./data/rilapay` | 真实收款建议换 MySQL，并做定时备份 |

改完以上 5 项后，建议把 `RILAPAY_PRODUCTION_HARDENING=true` 打开：在 `RILAPAY_CHANNEL_MODE=real` 下，只要事件密钥仍为默认值、回调白名单为空、请求验签关闭，或任一渠道实际为 `SANDBOX`/`MOCK`，服务启动即失败并列出全部违规项（不会带病运行）。未配齐时可先保持 `false`（只告警不阻塞）。

---

## 9. 本轮已修的代码缺陷（对应"为什么之前跑不通"）

| # | 问题 | 影响 | 修复位置 |
| --- | --- | --- | --- |
| 1 | 支付宝 `time_expire` 传的是 `2026-12-15T00:03:36+08:00` | 支付宝只接受 `yyyy-MM-dd HH:mm:ss`，下单会被判参数非法 | `Times.alipayDateTime()` + `AlipayAdapter` 三处 |
| 2 | 支付宝回调验签把**文件路径字符串**当公钥用 | 用文件方式配置公钥时，回调验签 100% 失败，订单永远不 PAID | `AlipayAdapter.publicKeyText()` |
| 3 | 微信回调只要 `event_type` 不以 `REFUND` 开头就当成支付成功 | `TRANSACTION.CLOSED` 等事件会把未支付的单标成 PAID（资金风险） | `WechatPayAdapter.parseNotify()` 增加事件+状态双重校验 |
| 4 | `ALIPAY_SANDBOX` 开关不生效 | 切了开关网关没变，用沙箱 APPID 打生产网关 → `isv.invalid-app-id` | `AlipayAdapter.gatewayUrl()` |
| 5 | H5 缺 `app_url` 只回模糊的 `PARAM_ERROR` | 无法定位 | 提前抛 `H5_APP_URL_MISSING` |
| 6 | 新商户平台证书模式失败后静默回落 MOCK | 以为通了，其实是假单 | `ChannelRegistry` 启动 WARN 明确指引改公钥模式 |

> 修完已跑全量测试：`Tests run: 25, Failures: 0, Errors: 0`。
