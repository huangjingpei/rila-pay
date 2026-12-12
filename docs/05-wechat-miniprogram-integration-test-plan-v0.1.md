# 微信小程序支付接入与真机测试方案（v0.1）

| 项 | 内容 |
| --- | --- |
| 文档编号 | 05 |
| 状态 | Draft；**真机验收前置条件未满足，当前仅完成代码与 stub 联调** |
| 编写日期 | 2026-12-12 |
| 上游依据 | `01-payment-requirements-v0.1.md`（§1.2 S3、§1.3、§2.4、§3.3、§4）、`02-unified-payment-api-v0.1.md`（P1/P2/P3/P14、channelParams、错误码） |
| 演示代码 | `apps/wechat-miniprogram` |
| 适用端 | 微信小程序（JSAPI 支付的小程序场景，`wx.requestPayment`） |

> **前置条件标注（用户当前只有安卓手机）**：本文 §7 的真机步骤需要「已认证企业小程序 + 小程序备案 + 商户号 JSAPI 权限 + AppID 绑定 + 另一台可登录该小程序管理员的微信设备/本人微信」。在当前资质与设备未齐备前，只能执行 §5 的 stub 联调和 §6 的开发者工具模拟，**不得声称真机已验证**。

---

## 1. 端内实现（代码结构）

| 文件 | 职责 |
| --- | --- |
| `pages/index/index.js` | P14 能力渲染、金额/标题输入、P1 下单、`wx.requestPayment`、跳结果页 |
| `pages/result/result.js` | P2 轮询（2s/次，最多 45 次）、手动重新查询（`refresh=true`）、P3 关单、返回商户页 |
| `services/api-client.js` | 唯一 HTTP 出口：`X-Request-Id/X-Timestamp/X-Nonce/X-Signature/Idempotency-Key`、统一包络解析、`ApiError` |
| `services/signer.js` | 签名适配：`stub` 占位签名 / `signService` 代签 |
| `utils/error-map.js` | 统一错误码 → 文案与可重试性（不新增码） |
| `utils/format.js` | 元→分定点换算、`outTradeNo` 生成 |
| `config/index.js` | 基地址、签名模式、AppID、openId 占位、超时与轮询参数 |

支付时序：

```
本页 ──P14──▶ 能力列表（决定按钮可用性）
  │
  ├──P1(openId/appId)──▶ data.payment.channelParams
  │        { appId, timeStamp, nonceStr, package: "prepay_id=...", signType: "RSA", paySign }
  │
  ├──wx.requestPayment(...)──▶ 微信收银台（半层弹窗，结束后回到当前小程序）
  │
  └──success/fail 仅提示──▶ 结果页 ──P2 轮询──▶ PAID / CLOSED / PAYING
```

约束：端侧不出现任何微信渠道接口路径，`prepay_id`/`paySign` 均由统一接口返回（01 §2.5.1）。

---

## 2. AppID 与绑定关系

| # | 项 | 占位位置 | 绑定关系 | 缺失现象 |
| --- | --- | --- | --- | --- |
| 1 | 小程序 AppID | `project.config.json` → `appid`、`config/index.js` → `appId` | 占位 `wxPLACEHOLDER0000000` | 开发者工具无法预览；真机报「appid 不合法」 |
| 2 | 小程序**微信认证**（企业） | 微信公众平台 | 未认证不能绑定商户号、不能开通支付 | 商户平台绑定 AppID 失败 |
| 3 | **小程序备案** | 公众平台 → 设置 → 小程序备案 | 未备案无法上架/发布 | 体验版可用，正式版不可发布 |
| 4 | 微信支付商户号 | 服务端 `WECHAT_MCH_ID` | 与 #1 的小程序 AppID 绑定（经营场景管理/AppID 授权） | P1 返回 `30004` 或渠道报「appid 与 mchid 不匹配」 |
| 5 | JSAPI 支付权限（小程序场景） | 商户平台 → 产品中心 | 需人工审核开通 | `30004`；收银台应隐藏微信方式 |
| 6 | 用户 `openId` | `config/index.js` → `openId` 占位 | 必须属于 #1 的 AppID（同主体），真实链路用 `wx.login` + 服务端 `code2Session` 换取 | `30005 用户标识无效` |
| 7 | 商户 API 证书 + APIv3 密钥 | 服务端环境变量 | 仅服务端持有 | `30002`；回调无法解密 |

> 注意：**小程序支付不需要配置「JSAPI 支付授权目录」**（那是公众号网页支付场景），也不需要网页授权域名；但必须有 `request` 合法域名（§3）。

---

## 3. 后台配置清单

| 配置项 | 位置 | 是否必需 | 说明 |
| --- | --- | --- | --- |
| 小程序微信认证 | 微信公众平台 | 是 | 企业主体，约 300 元/年（以官方为准） |
| 小程序备案 | 公众平台 → 设置 | 是（发布前） | 工信部审核，周期较长，建议并行启动 |
| 服务器域名白名单（`request` 合法域名） | 公众平台 → 开发 → 开发设置 → 服务器域名 | 是（体验版/正式版） | 必须 HTTPS、已备案、TLS 1.2+；填统一支付服务域名（不含路径） |
| AppID 与商户号绑定 | 商户平台 → 经营场景管理 | 是 | 需小程序管理员确认 |
| JSAPI 支付权限 | 商户平台 → 产品中心 | 是 | 审核开通 |
| 支付回调 notify_url | 服务端配置 | 是 | 公网 HTTPS，Android/小程序端都不配置 |
| 业务域名 / webview 域名 | 公众平台 | 否 | 本 Demo 不使用 webview |
| 隐私协议与用户信息 | 公众平台 → 设置 → 服务内容声明 | 是（上线要求） | 本 Demo 仅采集 openId（应由服务端持有） |

> 开发阶段可在开发者工具「详情 → 本地设置 → 不校验合法域名、web-view（业务域名）、TLS 版本以及 HTTPS 证书」临时跳过，**但真机体验版/正式版必须配置合法域名**。

---

## 4. 占位配置对照表

| 配置 | 位置 | 占位值 | 缺配置行为 | 需用户提供 |
| --- | --- | --- | --- | --- |
| 服务基地址 | `config/index.js` → `PRESETS.stub.baseUrl` | `http://127.0.0.1:8787/v1` | 真机不可达 127.0.0.1 → `50002` | 统一支付服务 HTTPS 域名 |
| 签名模式 | `config/index.js` → `ENV/SIGN_MODE` | `stub` | `signService` 且 URL 空 → 请求前报「签名服务未配置」 | BFF 代签方案 |
| AppID | `project.config.json` / `config/index.js` | `wxPLACEHOLDER0000000` | 无法真机预览；P1 可能 `30005` | 已认证小程序 AppID |
| openId | `config/index.js` → `openId` | `oSTUB_OPENID_DEMO_0001` | 真实渠道必然 `30005` | 真实 openId 获取链路（需服务端） |
| 商户参数 | 服务端环境变量 | 空 | 渠道 mock 或 `30004` | 商户号、证书、APIv3 密钥 |

---

## 5. 本地 stub 联调（当前可执行）

1. 启动 stub 网关：

   ```powershell
   node backend/mock-gateway/server.js
   ```

2. 微信开发者工具 → 导入项目 → 目录选 `apps/wechat-miniprogram` → AppID 可先选「测试号」（或填占位后忽略告警）。
3. 详情 → 本地设置 → 勾选「不校验合法域名…」。
4. 编译后：能力区应显示 `WECHAT · 小程序支付 → 可用`；点支付会走到 `wx.requestPayment` 并因占位参数失败（这是预期，见 B1），页面会跳结果页。
5. 打开 `http://127.0.0.1:8787/` 控制台，对订单点「模拟支付成功」，结果页会自动轮询到「支付成功」。
6. 验证「关闭订单（P3）」「重新查询」按钮与 `30004` 场景（重启网关时设 `DISABLED_SCENES=WECHAT:MINI_PROGRAM`，按钮应置灰）。

---

## 6. 支付成功后回到商户页与结果确认

1. 小程序内支付是**半层弹窗**，支付结束（成功/取消/失败）后自动回到小程序当前页，无需 deeplink 回跳。
2. `wx.requestPayment` 的 `success` 仅表示客户端流程结束；本 Demo 立即 `wx.navigateTo` 到结果页并启动 P2 轮询。
3. 结果页判定规则：
   - `PAID`：展示「支付成功」+ `channelTradeNo` + `paidAt`，停止轮询；
   - `PAYING/INIT`：继续轮询，最多 90s，超时提示可手动查询；
   - `CLOSED`：展示已关闭，提示重新下单；
   - `stale=true`：提示「渠道暂不可用，结果来自本地」，不作为失败；
   - 错误码 `30003/50002/40003`：按可重试处理并显示 code；其他码停止轮询。
4. 「返回商户页」= `wx.navigateBack`（失败则 `reLaunch` 到首页）。
5. `fail` 分支：`errMsg` 含 `cancel` 视为用户取消，其余按「调起失败」提示，仍进入结果页以服务端状态为准。
6. 杀进程/退出小程序后重进：Demo 未持久化订单（可用 `wx.setStorageSync` 扩展），生产应由服务端下发未完成订单再 P2。

---

## 7. 真实测试方案（真机，前置条件未满足）

### 7.1 前置条件

| # | 条件 | 说明 |
| --- | --- | --- |
| P1 | 已认证企业小程序（AppID 非测试号） | 测试号无法绑定商户号 |
| P2 | 小程序已备案 | 体验版可先用，正式发布必须 |
| P3 | 商户号 + JSAPI 权限 + AppID 绑定 | 否则 P1 返回 `30004` |
| P4 | `request` 合法域名已配置（HTTPS） | 否则真机报 `url not in domain list` |
| P5 | 服务端可换取真实 `openId`（`code2Session`） | Demo 当前用占位 openId，真实渠道会 `30005` |
| P6 | 真机（Android 也可，微信版本较新）+ 本人微信号为该小程序体验成员 | 体验版需在公众平台添加体验成员 |
| P7 | 真金小额预算（微信 APIv3 无沙箱） | 参考 01 §4.2 |

### 7.2 步骤与预期

| 步骤 | 操作 | 预期结果 | 失败排查 |
| --- | --- | --- | --- |
| 1 | 开发者工具上传 → 设为体验版 → 手机微信扫码 | 可打开体验版小程序 | 无体验权限 → 添加体验成员 |
| 2 | 打开首页，等能力加载 | `WECHAT · 小程序支付 → 可用` | `50002` → 域名/网络；`30004` → 权限未开通 |
| 3 | 输入 0.01 元，点支付 | 调起微信收银台 | `requestPayment:fail` → 见下表 |
| 4 | 完成支付 | 返回小程序 → 结果页 5s 内「支付成功」 | 一直「支付中」→ 查服务端回调/查单补偿 |
| 5 | 再下一单并取消 | 结果页显示「支付中」或取消提示，可关单 | 关单失败 → 服务端未调渠道关单 |
| 6 | 服务端发起退款 | P2 显示 `REFUNDED`/`refundedAmount` 正确 | 退款为服务端用例（01 §4.4 C-17/C-18） |

### 7.3 常见报错与排查（真机）

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `requestPayment:fail parameter error` | `paySign`/`timeStamp`/`package` 不匹配；`signType` 非 `RSA`；后端二次签名串拼错（缺少换行或 `prepay_id=` 前缀） | 用服务端日志比对签名原文 `appId\ntimeStamp\nnonceStr\npackage\n` |
| `requestPayment:fail`（无细节） | 商户号未绑定该 AppID、JSAPI 权限未开通、`prepay_id` 过期/复用 | 查 P1 返回与商户平台产品权限 |
| `30005 用户标识无效` | `openId` 与 AppID 非同主体或为占位值 | 用 `wx.login` + 服务端换真实 openId |
| `url not in domain list` | 未配置合法域名或用了 HTTP | 配置 HTTPS 域名；开发期勾选「不校验合法域名」 |
| 真机请求超时 | 用了 `127.0.0.1` 或局域网 IP 未配置 | 用可公网/局域网访问的域名；开发者工具「真机调试」会走手机网络 |
| 支付成功但订单未变 | 回调地址不可达、验签失败、金额单位换算错误 | 查回调日志、`appid/mchid` 一致性、金额是否为分 |
| `30002` | 商户证书/私钥不匹配或过期 | 重新下载证书、核对序列号 |
| 小程序审核被拒 | 类目与实际功能不符、无支付场景说明 | 按 §3 完善类目与隐私协议 |

---

## 8. 阻塞点与需用户提供

| 编号 | 阻塞点 | 解除方式 |
| --- | --- | --- |
| W1 | 无已认证小程序与商户号绑定 | 提供 AppID、商户号，完成认证/绑定/JSAPI 权限 |
| W2 | 无备案与合法域名 | 提供已备案 HTTPS 域名 |
| W3 | 无真实 `openId` 获取链路 | 服务端实现 `code2Session`（或由后端会话下发 openId） |
| W4 | 客户端签名私钥不能进小程序包 | 服务端关验签或提供代签服务（同 Android B3） |
| W5 | 微信无沙箱 | 预留真金小额测试预算 |

需用户填写：

```text
1) 微信小程序 AppID：
2) 小程序是否已微信认证 / 已备案：
3) 微信支付商户号（已与上述 AppID 绑定？）：
4) 统一支付服务 HTTPS 域名（用于 request 合法域名）：
5) 体验成员微信号（用于体验版真机测试）：
6) openId 获取方案：□ 服务端 code2Session  □ 其他：
```
