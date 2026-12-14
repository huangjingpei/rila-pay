# 12 · Android 支付宝 APP 支付打通（0.1 元真实收款）

目标：Android 手机点「支付宝支付」→ 拉起支付宝收银台 → 付 **0.1 元** → 钱进企业对公账户 →
服务端订单变 `PAID`。全程真实资金，不走沙箱。

当前阶段：**除支付宝开放平台资质外，其余全部就绪。**

---

## 一、已完成（本仓库现状，可直接核对）

| 项 | 值 / 位置 |
| --- | --- |
| 服务端 APP 支付实现 | `AlipayAdapter#appPrepay` → `alipay.trade.app.pay`，`productCode=QUICK_MSECURITY_PAY` |
| 返回形态 | `nextAction=SDK`，`channelParams.orderStr`（客户端交给 `PayTask.payV2`） |
| Android 调用链 | `MainActivity#launchAlipay` → `PayTask(activity).payV2(orderStr, true)`（非主线程） |
| 支付宝 SDK | `com.alipay.sdk:alipaysdk-android:15.8.17` |
| 端侧网关地址 | `https://rilapay.graddu.com/v1`（debug / release 均已切换） |
| 包名 | `com.rilapay.demo` |
| 应用签名（MD5） | `42db592f113e27131d62f5b634174c66` |
| 签名密钥库 | `apps/android/keystore/rilapay-release.jks`（口令在 `keystore.properties`，两者均不入库） |
| APK 产物 | `apps/android/app/build/outputs/apk/debug/app-debug.apk` |
| 应用私钥（PKCS8） | `backend/config/certs/alipay_app_private_key.pem`（600） |
| 应用公钥（待上传） | `backend/config/certs/alipay_app_public_key.pem` |
| 回调地址 | `https://rilapay.graddu.com/v1/notify/alipay`（公网实测可达） |

已实测：`POST /v1/payments`（ALIPAY / APP / 10 分）→ `code=0`，`nextAction=SDK`，
`total_amount=0.10`，`channelMode=MOCK`（缺 APPID 时按设计降级为 MOCK）。

---

## 二、你必须完成的 5 步（支付宝开放平台）

> 主体要求：企业支付宝账号且**已通过实名认证**。APP 支付是「需签约」产品，审核通常 1~2 个工作日。

### 1. 创建应用

开放平台 → 控制台 → 网页&移动应用 → **创建应用** → 应用类型选「**移动应用**」
（不要选「网页应用」，类型决定能否签约 APP 支付）。

### 2. 填应用信息（这里填的两个值必须一字不差）

应用详情 → 开发设置 → **接口加签方式** 与 **应用信息**：

| 字段 | 填什么 |
| --- | --- |
| 应用名称 / 图标 / 简介 | 按实际填，简介里别写"支付"以外的敏感词 |
| 包名 | `com.rilapay.demo` |
| 应用签名 | `42db592f113e27131d62f5b634174c66` |
| 应用类型 | 移动应用 |

**应用签名取错是最常见的失败点**：它必须等于最终安装到手机上那个 APK 的签名证书 MD5。
本项目已把 debug 与 release 都指向同一个密钥库，所以两者一致；一旦你换机器重新生成
`rilapay-release.jks`，必须回开放平台改这一项，否则拉起报 `ALI40247` / 系统繁忙。

### 3. 上传应用公钥（接口加签方式 = 公钥模式 / RSA2）

把 `backend/config/certs/alipay_app_public_key.pem` 的**全部内容**（含
`-----BEGIN PUBLIC KEY-----` 与结束行）粘贴到「接口加签方式 → 公钥」里保存。

保存后页面才会显示 **支付宝公钥** —— 那是另一把钥匙，要复制回来给我：

```
- 应用公钥：我们自己生成、自己持有私钥，上传给支付宝验我们的签名 → alipay_app_public_key.pem
- 支付宝公钥：支付宝生成，用来验支付宝回调给我们的签名 → alipay_public_key.pem
```

**这两把搞反，回调验签必然失败**：钱扣了、订单停在 `PAYING`，报错只有 `SIGN_ERROR`，不告诉原因。

### 4. 签约「APP 支付」

应用详情 → 产品绑定 → 添加产品 → **APP 支付** → 提交签约。
同时确认账户中心 → 产品中心里 **APP 支付** 状态为「已生效」。

### 5. 拿 APPID

应用详情页顶部 **APPID**，形如 `2021xxxxxxxxxxxx`。把它给我。

---

## 三、拿到 APPID 之后我做什么（你不用动手）

```bash
# 1. 写 APPID（其余 3 个 ALIPAY 项已就位）
vim backend/config/rilapay.env     # ALIPAY_APP_ID=2021xxxxxxxxxxxx

# 2. 放支付宝公钥（把开放平台复制的那个存成）
#    backend/config/certs/alipay_public_key.pem

# 3. 同步到服务器并发布；脚本会自动把相对路径改写成 /opt/rilapay/config/certs/...
cd backend/deploy/tencent && bash deploy.sh --sync-config --full

# 4. 确认渠道真的切到真实
bash deploy.sh --status     # ALIPAY 必须 mode=REAL
```

`mode` 还是 `MOCK` 就**不要下单** —— MOCK 返回占位 `orderStr`，支付宝会提示"系统繁忙"，
更糟的情况是让你误以为链路已通。

## 四、下单与付款（0.1 元）

```bash
cd backend/scripts
bash create-test-order.sh          # 默认 ALIPAY / APP / 10 分 = 0.1 元
```

脚本会先确认 `mode=REAL`，再建单并打印 `outTradeNo` 与 `orderStr`。

手机端两条路，任选：

- **装 APK 走完整链路**（推荐）：把 `app-debug.apk` 装到 Android 手机 → 金额框已默认 `0.1`
  → 点「支付宝支付」→ 拉起支付宝 → 付款。
- **不装 APK**：把脚本打印的 `orderStr` 拿去做任意 SDK 调用，或用 PC 页面 `pc.html`。

## 五、验收：三处证据必须同时成立

1. 查订单：`status=PAID`、`channelTradeNo` 非空、`paidAmount=10`
2. 支付宝商家平台「交易记录」能搜到同一笔 **0.10 元**，收款方是本企业对公账户
3. `AlipayAdapter#parseNotify` 已处理回调（`/v1/notify/alipay` 日志有记录）

只有 1 成立、3 无记录 → 回调没进来：先查 `ALIPAY_NOTIFY_URL` 是否公网 HTTPS 可达
（`curl -s -o /dev/null -w '%{http_code}' -X POST https://rilapay.graddu.com/v1/notify/alipay`，
返回 400 属正常，表示已进应用）。

退款验证：`POST /v1/payments/{outTradeNo}/refunds`，金额 10，确认原路退回。

## 六、APP 支付常见错误对照

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 拉起后"系统繁忙，请稍后重试" | 包名/应用签名与开放平台不一致，或 APPID 未签约 APP 支付 | 核对 MD5 与包名；确认产品已生效 |
| `ALI40247` | 应用未上线/未审核通过就调 APP 支付 | 应用提交审核并等通过 |
| `ALIN10070` / `isp.unknow-error` | 应用私钥与上传的应用公钥不是一对 | 重新导出公钥覆盖上传 |
| `40004 ACQ.TRADE_NOT_EXIST` | 订单号不存在或跨应用查询 | 确认 outTradeNo 与下单一致 |
| 下单返回 `SIGN_ERROR` | 服务端配置的私钥错误，或网关地址指向沙箱 | `ALIPAY_SANDBOX=false`，私钥用 PKCS8 |
| 付款成功但订单一直 `PAYING` | 回调地址不通 / 验签失败（用了应用公钥而非支付宝公钥） | 换支付宝公钥，查 nginx `notify` 日志 |

## 七、上线前必须改的默认值

| 配置 | 当前 | 上线值 |
| --- | --- | --- |
| `RILAPAY_API_SIGNATURE_ENABLED` | `false` | `true`，同时 App 侧 `SIGN_MODE` 改 `signService` |
| `RILAPAY_EVENT_SECRET` | 随机值 | 保持不变，勿外泄 |
| 后台 `/actuator`、mock 页面 | 已由 Nginx 屏蔽 | 保持 |
