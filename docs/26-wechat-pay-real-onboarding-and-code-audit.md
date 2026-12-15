# 26 · 微信支付真实环境接入操作手册（开发侧逐步）

> 目标：把微信支付从当前 `MOCK` 切到真实收款（Android APP 支付 + 回调 + 退款 + 对账）。
> 平台规则依据：`docs/11`（微信商户号/开放平台实测整理）+ `docs/08`（配置清单）；本文按当前代码逐项核对。
> 本项目基线：`568c812` + 本次安卓微信提示修复；微信**没有官方沙箱**，配置齐全后 `mode=REAL` 即为真钱交易。

## 0. 先看结论

- 微信支付按「APIv3 + 微信支付公钥模式」实现：APP / H5 / JSAPI / 小程序 / Native 下单、查单、关单、退款、退款查询、回调验签解密、账单下载与对账均已具备；主链路无需改业务代码。
- 真实上线三个硬前置：**商户号 + APIv3 密钥 + 商户 API 证书**、**微信支付公钥及公钥 ID（新商户只有公钥模式）**、**AppID 与商户号绑定并开通 APP 支付**。
- **微信没有沙箱环境**，不能像支付宝那样先跑虚拟资金；填完真实参数后第一笔就是真钱，建议 0.10 元小额验证后立刻退款。
- 只先上微信时，`RILAPAY_CHANNEL_MODE=auto`（微信配置齐→REAL，支付宝按自身配置决定）；`RILAPAY_PRODUCTION_HARDENING` 保持 `false`，等四项安全配置与两个渠道都齐再开。

---

## 1. 资料准备（全部提前备齐）

| 资料 | 要求 / 本项目值 | 用途 |
|---|---|---|
| 营业执照 | 彩色扫描件/照片，信息清晰无遮挡 | 商户号注册 + 开放平台企业认证 |
| 法定代表人身份证 | 正反面 | 商户号注册 |
| 对公银行账户 | 开户名必须与营业执照主体完全一致 | 商户号打款验证、结算账户 |
| 超级管理员信息 | 法人或经办人身份证、手机号、邮箱（邮箱需未注册过微信支付） | 商户号注册/管理 |
| 微信开放平台账号 | 企业认证（需营业执照、对公账户等，费用与要求以开放平台为准） | 创建移动应用拿 AppID |
| 移动应用名称、图标、简介 | 非「测试/test」类名称 | 开放平台移动应用审核 |
| Android 包名 | `com.rilapay.demo`（`app/build.gradle` 的 `applicationId`） | 开放平台移动应用登记 |
| Android 应用签名（MD5） | `42db592f113e27131d62f5b634174c66`（去冒号小写；由 `apps/android/keystore/rilapay-release.jks` 实测） | 开放平台移动应用登记 |
| 签名密钥库 | `apps/android/keystore/rilapay-release.jks` + `keystore.properties`（已 gitignore，**离线备份**） | 打包签名必须与登记一致，换库会导致已登记签名失效 |
| 回调地址 | `https://rilapay.graddu.com/v1/notify/wechat`（公网 HTTPS、不能带参数） | 支付/退款结果异步通知 |
| 结算/费率 | 以商户平台签约页/协议为准；结算到对公账户（通常 T+1，以平台显示为准） | 财务确认 |
| 可选：服务号/小程序/网站应用 | 仅在需要 H5/JSAPI/NATIVE 时准备对应 AppID 与域名备案 | 对应场景开通 |

---

## 2. 网页开通顺序（平台侧一步步点）

### 2.1 注册微信支付商户号

1. 打开 <https://pay.weixin.qq.com> →「接入微信支付」→ 主体选**企业**。
2. 用未注册过微信支付的邮箱注册，填超级管理员信息、营业执照、法人身份证、**对公银行账户**。
3. 微信向对公账户打一笔随机小额验证；到账后在页面回填金额，审核通过后得到 **商户号 `mch_id`**（页面显示的数字，约 10 位）。
4. 确认商户平台「账户中心 → 结算账户」为对公账户。

### 2.2 开放平台创建移动应用并拿 AppID

1. 打开 <https://open.weixin.qq.com> → 管理中心 → 创建**移动应用**（完成企业认证）。
2. Android 信息填：应用包名 `com.rilapay.demo`、应用签名 `42db592f113e27131d62f5b634174c66`（小写去冒号）。
3. 提交审核，通过后得到 **AppID**（`wx` 开头）。
   - 若已有通过审核的移动应用，核对包名/签名后直接复用 AppID。
   - 不要用公众号/小程序 AppID 替代 APP 支付的移动应用 AppID。

### 2.3 商户平台绑定 AppID 并开通 APP 支付

1. 商户平台 → 产品中心 → **APP支付** → 申请开通（按页面提示补材料）。
2. 商户平台 → 产品中心 → **AppID 账号管理** → 添加/关联 2.2 的移动应用 AppID，并按页面提示完成确认（可能需 AppID 侧确认）。
3. 确认「APP支付」状态为已开通；未绑定 AppID 就下单会报 `APPID_MCHID_NOT_MATCH`。
   - 需要 H5/JSAPI/Native/小程序时再分别开通对应产品并配置域名/授权目录/AppID。

### 2.4 账户中心 → API 安全（一次拿齐四样）

| 要拿的东西 | 操作 | 落到哪里 |
|---|---|---|
| **APIv3 密钥**（32 位字母数字） | 「APIv3 密钥」→ 设置（**设置后不可查看，只能重设**） | `WECHAT_API_V3_KEY` |
| **商户 API 证书** | 「商户API证书」→ 申请 → 用微信证书工具生成 `apiclient_key.pem`（私钥）与 `apiclient_cert.pem`（证书） | `WECHAT_MERCHANT_PRIVATE_KEY_PATH` 指向 `apiclient_key.pem` |
| **商户证书序列号** | 证书页面显示，或 `openssl x509 -in apiclient_cert.pem -noout -serial` 取 `serial=` 后 40 位十六进制（大写） | `WECHAT_MERCHANT_SERIAL_NUMBER` |
| **微信支付公钥 + 公钥 ID** | 「微信支付公钥」→ 下载 `pub_key.pem`，页面同时给出 `PUB_KEY_ID_...` | `WECHAT_PLATFORM_PUBLIC_KEY_PATH` + `WECHAT_PLATFORM_PUBLIC_KEY_ID` |

> **新商户（2024-10 之后）没有「平台证书」可下载，只能用微信支付公钥模式**（本代码优先按该模式工作）。老商户若页面有「平台证书」，代码也能退回到 SDK 自动下载平台证书的模式，但不要与新商户流程混用。

---

## 3. 证书与公钥落地

本地放在 `backend/config/certs/`（该目录被 `.gitignore` 忽略）；服务器放到 `/opt/rilapay/config/certs/`。

```text
backend/config/certs/
├── apiclient_key.pem        # 商户 API 证书私钥（权限 600，绝不入库）
├── apiclient_cert.pem       # 商户 API 证书（可选，仅用于取序列号/留存）
└── wechatpay_pub_key.pem    # 微信支付公钥
```

- 私钥若是 PKCS1（`BEGIN RSA PRIVATE KEY`），先转 PKCS8（`BEGIN PRIVATE KEY`）：
  ```bash
  openssl pkcs8 -topk8 -inform PEM -in apiclient_key.pem -outform PEM -nocrypt -out apiclient_key_pkcs8.pem
  ```
- 传服务器（可用 `bash deploy.sh --sync-config`，或 scp 后 `chmod 600 /opt/rilapay/config/certs/*.pem`）。

---

## 4. 服务端配置（`/opt/rilapay/config/rilapay.env`）

只接 Android APP 支付时的最小配置：

```ini
# 让渠道各自判断：微信参数齐→REAL，支付宝按自身配置
RILAPAY_CHANNEL_MODE=auto

WECHAT_MCH_ID=1900000001
WECHAT_API_V3_KEY=<32位字母数字>
WECHAT_MERCHANT_SERIAL_NUMBER=<40位十六进制大写证书序列号>
WECHAT_MERCHANT_PRIVATE_KEY_PATH=/opt/rilapay/config/certs/apiclient_key.pem

# 微信支付公钥模式（新商户必须）
WECHAT_PLATFORM_PUBLIC_KEY_PATH=/opt/rilapay/config/certs/wechatpay_pub_key.pem
WECHAT_PLATFORM_PUBLIC_KEY_ID=PUB_KEY_ID_xxxxxxxxxxxxxxxx
# 公钥模式下必须留空
WECHAT_PLATFORM_CERTIFICATE_PATH=

WECHAT_NOTIFY_URL=https://rilapay.graddu.com/v1/notify/wechat
WECHAT_APP_ID_APP=wxXXXXXXXXXXXXXXXX

# 其余场景不需要时留空（不要随便填占位值，否则会被当成已配置）
WECHAT_APP_ID_H5=
WECHAT_APP_ID_JSAPI=
WECHAT_APP_ID_MINI_PROGRAM=
WECHAT_APP_ID_NATIVE=
```

要点：
- `WECHAT_API_V3_KEY` 必须是 32 位；代码只校验非空、不校验长度，填短了会在回调解密时才报错。
- `WECHAT_PLATFORM_CERTIFICATE_PATH` 在公钥模式下留空；它与公钥二选一，同时配置时公钥优先。
- `WECHAT_H5_DOMAIN`、`WECHAT_JSAPI_AUTH_DIR`、`WECHAT_JSAPI_OAUTH_DOMAIN`、`WECHAT_NATIVE_SITE_DOMAIN` 仅对应场景需要；仅做 APP 支付时留空即可。
- 两个渠道都真实接入后再考虑 `RILAPAY_CHANNEL_MODE=real` + `RILAPAY_PRODUCTION_HARDENING=true`（开启前必须配齐事件密钥、回调白名单、请求验签）。

---

## 5. 发布与验收

1. 备份 `rilapay.env`，按 §4 修改，上传 `apiclient_key.pem` / `wechatpay_pub_key.pem` 并设权限 600。
2. `systemctl restart rilapay`，启动日志应出现「渠道 WECHAT 使用真实适配器（官方 SDK 直连），模式=REAL」；`GET https://rilapay.graddu.com/v1/capabilities` 中 `WECHAT.mode == "REAL"`、`missingConfig` 为空。
3. Android 安装**登记签名一致的安装包**（重新打包安装本次修复后的 APK），`PAY_BASE_URL=https://rilapay.graddu.com/v1`。
4. 真实小额验证：App 下单 0.10 元 → 拉起正式微信收银台（微信无沙箱，直接真钱）→ 支付成功 → 服务端收到回调，订单变 `PAID`；控制台订单详情发起退款 → 退款成功 → 资金明细出现记录。
5. 次日检查 T-1 微信交易账单下载与对账结果（`BillParser` 支持微信 CSV 表头/汇总行/退款列）；若账单无权限在商户平台确认对账权限。
6. 资金路径：微信支付款项结算至商户号绑定的对公账户（通常 T+1，以商户平台结算页为准）。
7. 回滚：恢复备份的 `rilapay.env` 与旧证书，重启并确认能力接口恢复原模式。

---

## 6. 代码实现完整性检查

| 能力 | 代码位置 | 结论 |
|---|---|---|
| APIv3 配置（公钥模式/自动证书） | `WechatPayAdapter.buildConfig()` | ✅ 公钥模式 `RSAPublicKeyConfig`；未配公钥则回落 `RSAAutoCertificateConfig`（SDK 自动下载平台证书） |
| APP 支付下单 | `WechatPayAdapter.appPrepay()` | ✅ 返回 `appId/partnerId/prepayId/package/nonceStr/timeStamp/sign` |
| H5 / JSAPI / 小程序 / Native 下单 | `h5Prepay` / `jsapiPrepay` / `nativePrepay` | ✅ 已实现；JSAPI/小程序需 `openId`，H5 需 `WECHAT_H5_DOMAIN` 或 `returnUrl`（http/https） |
| 查单 / 关单 | `query` / `close` | ✅ 走 APIv3 通用订单接口，对 APP/JSAPI/Native/H5 均有效 |
| 退款 / 退款查询 | `refund` / `queryRefund` | ✅ 含退款 `notify_url`；累计防超退在 `RefundService` |
| 回调验签与解密 | `parseNotify` + `NotificationParser` | ✅ 校验 `TRANSACTION.SUCCESS`、`mchid`、`trade_state`，退款事件映射成功/失败；金额/币种校验与幂等在下游 `PaymentService`/`RefundService` |
| 对账单下载与解析 | `downloadBill` + `BillParser` | ✅ 代码已实现；真实账单权限与格式需上线后 T-1 实测确认 |
| 平台证书路径配置 | `WECHAT_PLATFORM_CERTIFICATE_PATH` | ⚠️ 只用于启动就绪判定，适配器并**不读取该文件**（证书模式走 SDK 自动下载）；新商户直接用公钥模式 |
| APIv3 密钥长度校验 | `ChannelRegistry` 仅判非空 | ⚠️ 不检查是否 32 位，短密钥会在运行时解密失败 |
| 退款通知 `mchid` 校验 | `parseNotify` 退款分支 | ⚠️ 未显式比对退款通知的 `mchid`（支付通知已比对）；依赖平台签名与通知地址，风险低 |
| 能力声明 | `capability()` | ⚠️ 五个场景均标可用，不检测产品是否已开通/AppID 是否绑定；未开通时调用会返回渠道错误码 |
| Android 微信支付 | `MainActivity.launchWechat` | ✅ 使用服务端返回的 `appId`，`WXPayEntryActivity` 已注册；已修复提示文案、移除「Stub 参数」误导日志，并新增必填参数缺失拦截（需重装 APK 生效） |
| Android 请求验签 | `AppConfig.SIGN_MODE="stub"` | ⚠️ 仅适用于 `RILAPAY_API_SIGNATURE_ENABLED=false`；开启验签前需先做代签服务 |
| `WECHAT_APP_ID` 构建占位 | `app/build.gradle` | ⚠️ `wxPLACEHOLDER0000001` 仅作兜底；实际 AppID 由服务端下单响应返回，不必写进 APK |

**总结**：微信支付「APP 下单 + 回调 + 查单 + 退款 + 对账」在 APIv3 公钥模式下代码完整，具备接真实环境条件；上线前只需按 §1–§5 备齐商户号、AppID 绑定、APP 支付产品、APIv3 密钥/商户证书/微信支付公钥，并重新安装本次修复后的 APK。微信无沙箱，首笔即真实资金，请先用 0.10 元验证后立即退款。
