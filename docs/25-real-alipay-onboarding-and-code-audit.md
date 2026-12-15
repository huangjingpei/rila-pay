# 25 · 支付宝真实环境接入操作手册（开发侧逐步）

> 目标：把已跑通的支付宝沙箱切到企业真实收款（Android APP 支付 + 回调 + 退款 + 对账）。
> 平台规则依据：`docs/10`（2026-12-12 核实）+ 支付宝官方《接口加签方式说明》`opendocs.alipay.com/common/02kf5p.md`（2026-12-16 复核）。
> 本项目基线：`334d26b`；本文所列「代码检查」结论基于该版本源码逐项核对。

## 0. 先看结论

- 按**公钥模式（密钥）**实现的主链路已完整：APP/H5/扫码下单、查单、关单、退款、退款查询、回调验签与幂等、金额/币种校验、账单下载与对账。切真实环境主要是**换正式 APPID/密钥 + 关闭沙箱开关**，无需改业务代码。
- **唯一结构性限制**：代码只支持公钥模式，不支持公钥证书模式；开放平台配置加签方式时**必须选「公钥」**，若选「证书」需先扩代码（见 §6）。
- **只先上支付宝时**，建议 `RILAPAY_CHANNEL_MODE=auto`（支付宝配置齐→REAL，微信缺参数→MOCK），`RILAPAY_PRODUCTION_HARDENING` 保持 `false`（开着会因微信非 REAL 和三项安全配置未齐拒绝启动）。
- 本次检查发现并已修复 1 个安卓隐患：能力查询未返回/失败时，旧代码会用兜底值把支付宝 SDK 置于沙箱环境。现已改为**拿不到服务端 mode 就拒绝拉起支付**，需重新打包装到手机后生效。

---

## 1. 资料准备（全部提前备齐，避免页面来回补）

| 资料 | 要求 / 本项目值 | 用途 |
|---|---|---|
| 营业执照 | 原件或加盖公章复印件 | 企业支付宝实名、产品签约 |
| 法定代表人身份证 | 原件或加盖公章复印件 | 实名认证 |
| 受益人身份证 | 直接/间接持股 >25% 的自然人；与法人同一人则免 | 实名认证 |
| 对公银行账户 | 户名与企业主体一致，准备开户行+账号 | 实名打款验证、结算账户 |
| 经办人资料 | 经办人身份证 + 加盖公章的授权/确认函（仅非法人办理时需要） | 意愿确认 |
| 企业支付宝账号 | 已实名；记住**主账号**（加签方式只能用主账号改） | 登录商家平台/开放平台；未注册按 `docs/10 §1` 做 |
| 应用名称、图标 | 非「测试/test」类名称；图标 320×320、<3MB | 创建开放平台应用 |
| Android 包名 | `com.rilapay.demo`（`app/build.gradle` 的 `applicationId`） | 开放平台登记 |
| Android 应用签名（MD5） | `42db592f113e27131d62f5b634174c66`（由 `apps/android/keystore/rilapay-release.jks` 实测得出，大小写敏感，小写无冒号） | 开放平台登记 |
| 签名密钥库 | `apps/android/keystore/rilapay-release.jks` + `apps/android/keystore.properties`（均被 `.gitignore` 忽略，**离线备份好**；换库/丢失会导致已登记签名失效） | 打包签名必须与登记一致 |
| 回调域名与 HTTPS | `https://rilapay.graddu.com`，`/v1/notify/alipay` 公网可达 | 支付结果异步通知 |
| 网站备案（仅开 H5 时需要） | 备案主体与支付宝账号主体一致，不一致需授权函 | 手机网站支付签约 |
| 结算/费率信息 | 以商家平台签约页与协议为准 | 财务核对 |

---

## 2. 网页开通顺序（平台侧一步步点）

1. **登录企业支付宝 / 商家平台**：<https://b.alipay.com>，确认账号已实名、主体正确；结算账户绑的是对公账户。
2. **创建正式应用**（不是沙箱应用）：开放平台控制台 <https://openhome.alipay.com> → 「创建应用」→ 类型选「网页/移动应用」→ 绑定上面这个收款企业账号 → 移动端信息填 Android 包名 `com.rilapay.demo` + 应用签名 MD5 `42db592f113e27131d62f5b634174c66`。
   - 正式应用 APPID 是 `2021...` 开头，**不要复用沙箱 `9021...` APPID 和沙箱密钥**，两套完全隔离。
3. **配置接口加签方式**：应用详情 → 开发设置 → 接口加签方式 → 设置 → 选「**公钥**」（不是「证书」）→ 算法选 **RSA2** → 上传 §3 生成的应用公钥。
   - 保存后页面显示「**支付宝公钥**」，复制它到 §3 的 `alipay_public_key.pem`。**不要填成应用公钥**（最常见错误，会报 `30002` 验签失败）。
4. **地址栏只填需要的**：
   - 授权回调地址、应用网关：本项目**不用填**。
   - 支付回调不走页面：下单接口的 `notify_url` 固定为 `https://rilapay.graddu.com/v1/notify/alipay`（已由服务端配置下发）。
5. **提交应用上线**（自研应用未上线时产品中心可能看不到开通入口）。
6. **商家平台 → 产品中心开通产品**（审核约 1 个工作日，结果短信+邮件）：
   - **APP支付（必需）**：Android 主路径；
   - 手机网站支付（仅使用 H5 时开；需 ICP 备案）；
   - 当面付（仅使用 PC 扫码 NATIVE 时开）。
   - 确认产品状态变成「已开通」再测真实支付。

> 平台页面名称可能改版，找不到入口时以线上页面为准，见 `docs/10` 逐节截图级说明。

---

## 3. 密钥生成与落地（公钥模式，RSA2 / PKCS8）

为真实环境**重新生成一对密钥**，不要沿用沙箱私钥。

```bash
cd /e/rilapay
# 1) 应用私钥（PKCS8，2048 位）
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 \
  -out backend/config/certs/alipay_app_private_key.pem
# 2) 导出应用公钥
openssl pkey -in backend/config/certs/alipay_app_private_key.pem -pubout \
  -out backend/config/certs/alipay_app_public_key.pem
# 3) 权限收紧
chmod 600 backend/config/certs/alipay_app_private_key.pem
```

- 把 `alipay_app_public_key.pem` 的**完整内容**上传到开放平台「应用公钥」输入框。
- 把平台显示的「支付宝公钥」保存为 `backend/config/certs/alipay_public_key.pem`。
- 这两个私钥/公钥文件在 `.gitignore` 的 `backend/config/certs/` 下，不会进仓库。
- 传到服务器：`/opt/rilapay/config/certs/alipay_app_private_key.pem`、`/opt/rilapay/config/certs/alipay_public_key.pem`，权限 `600`（可用 `bash deploy.sh --sync-config` 或 scp）。
- 可用下面命令核对本地私钥与应用公钥配对（输出应一致）：
  ```bash
  openssl pkey -in backend/config/certs/alipay_app_private_key.pem -pubout | openssl sha256
  openssl pkey -pubin -in backend/config/certs/alipay_app_public_key.pem | openssl sha256
  ```

---

## 4. 服务端配置（`/opt/rilapay/config/rilapay.env`）

```ini
# 只先上支付宝：auto 让支付宝 REAL、微信保持 MOCK
RILAPAY_CHANNEL_MODE=auto

# 支付宝正式参数
ALIPAY_APP_ID=2021xxxxxxxxxxxx
ALIPAY_APP_PRIVATE_KEY_PATH=/opt/rilapay/config/certs/alipay_app_private_key.pem
ALIPAY_PUBLIC_KEY_PATH=/opt/rilapay/config/certs/alipay_public_key.pem
ALIPAY_GATEWAY_URL=https://openapi.alipay.com/gateway.do
ALIPAY_SANDBOX=false
ALIPAY_NOTIFY_URL=https://rilapay.graddu.com/v1/notify/alipay
ALIPAY_WAP_RETURN_URL=https://rilapay.graddu.com/h5.html
```

要点：
- `ALIPAY_SANDBOX=false` 必须显式写；保持 `true` 会把正式密钥打到沙箱网关（`isv.invalid-app-id`）。
- 不要同时保留沙箱 APPID 或沙箱密钥文件；`ALIPAY_APP_PRIVATE_KEY_PATH` 指向的必须是新生成的正式私钥。
- `ALIPAY_SELLER_ID`、`ALIPAY_RETURN_URL` 当前代码**不读取**（见 §6），填了也不会生效；H5 同步回跳用 `ALIPAY_WAP_RETURN_URL`。
- `RILAPAY_PRODUCTION_HARDENING` 保持 `false`；等微信真实参数、回调白名单、事件密钥、请求验签都齐了再开。
- `RILAPAY_API_SIGNATURE_ENABLED` 保持 `false`（Android 目前是 `SIGN_MODE="stub"`，开启后 App 请求会全部 401）。

---

## 5. 发布与验收

1. 备份当前 `/opt/rilapay/config/rilapay.env`，按 §4 修改；确认 pem 已上传且 `chmod 600`。
2. `systemctl restart rilapay`，看启动日志：
   - 应出现「渠道 ALIPAY 使用真实适配器（官方 SDK 直连），模式=REAL」；
   - 不再有 `ALIPAY` 缺失参数提示；微信为 `MOCK` 属正常。
3. 调能力接口确认：`GET https://rilapay.graddu.com/v1/capabilities` 中 `ALIPAY.mode == "REAL"`、`missingConfig` 为空。
4. Android 端确认：安装包签名的证书 MD5 为 `42db592f113e27131d62f5b634174c66`、`PAY_BASE_URL=https://rilapay.graddu.com/v1`；重新打包安装本次修复后的 APK。
5. 真实小额验收：App 下单 0.10 元 → 拉起正式版支付宝（SDK 环境按能力返回自动切 ONLINE）→ 支付成功 → 控制台订单变 `PAID` → 控制台订单详情发起退款 → 退款成功 → 资金明细出现对应记录。
6. 次日 T-1 检查 `ReconDailyJob` 是否成功下载真实账单并生成对账结果；若报账单无权限，到商家平台确认对账/账单权限。
7. 资金路径说明：支付宝收款先进入商户支付宝余额，再按签约结算周期结算到对公银行账户，**不是支付成功即刻到账银行卡**。

回滚：恢复备份的 `rilapay.env`（以及旧证书文件）→ 重启 → 确认能力接口回到预期模式。

---

## 6. 代码实现完整性检查（逐项核对）

| 能力 | 代码位置 | 结论 |
|---|---|---|
| 生产/沙箱网关切换 | `AlipayAdapter.gatewayUrl()` | ✅ 完整：`sandbox=false` 走 `openapi.alipay.com`，可被 `ALIPAY_GATEWAY_URL` 覆盖 |
| APP 支付 `alipay.trade.app.pay` | `AlipayAdapter.appPrepay` | ✅ 完整（RSA2、orderStr、time_expire、passback_params） |
| 手机网站支付 `alipay.trade.wap.pay` | `wapPrepay` | ✅ 完整，返回 `formHtml`；回跳用 `ALIPAY_WAP_RETURN_URL` |
| 当面付 `alipay.trade.precreate` | `precreate` | ✅ 完整，返回 `qrCode` |
| 查单 / 关单 | `query` / `close` | ✅ 完整，含 `TRADE_NOT_EXIST` 处理 |
| 退款 / 退款查询 | `refund` / `queryRefund` | ✅ 完整；累计防超退在 `RefundService` |
| 回调验签与幂等 | `parseNotify` + `NotifyService` + `PaymentService` | ✅ 验签 `rsaCheckV1(RSA2)`、`app_id` 比对、金额/币种校验、事件幂等、状态 CAS 均已有 |
| 对账单下载与对账 | `downloadBill` + `ReconService` | ✅ 代码已实现；真实账单权限需上线后实测确认 |
| 公钥证书模式 | — | ❌ **未实现**：仅构造公钥模式 `DefaultAlipayClient`；平台必须选「公钥」 |
| `ALIPAY_SELLER_ID` | `RilapayProperties.Alipay.sellerId` | ⚠️ 只声明未读取，不参与回调 seller_id 校验（当前校验 `app_id`+验签） |
| `ALIPAY_RETURN_URL` | `RilapayProperties.Alipay.returnUrl` | ⚠️ 未被读取，无实际作用 |
| 能力声明与实际签约 | `AlipayAdapter.capability()` | ⚠️ APP/H5/NATIVE 均标可用，不检测产品是否已开通；未开通产品时调用会返回 `30004/30001` |
| Android SDK 环境切换 | `MainActivity.launchAlipay` | ✅ 已修复：不再因能力缺失兜底沙箱；拿不到服务端 mode 拒绝拉起（需重装新 APK 生效） |
| Android 请求验签 | `AppConfig.SIGN_MODE="stub"` | ⚠️ 仅适用于服务端 `RILAPAY_API_SIGNATURE_ENABLED=false`；开启验签需先做代签服务 |

**总结**：真实支付宝「APP 支付 + 回调 + 查单 + 退款 + 对账」按公钥模式代码已闭环，可以按 §1–§5 接入；唯二硬性前置是**平台选公钥模式**、**服务端配置指向正式环境且 `ALIPAY_SANDBOX=false`**；两个死配置与证书模式限制已在上面如实标注，不影响本次 APP 支付上线。
