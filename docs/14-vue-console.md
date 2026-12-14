# Vue3 支付运营控制台（/console/）

## 1. 访问方式

- 地址：`https://rilapay.graddu.com/console/`
- 登录令牌：服务器 `/opt/rilapay/config/rilapay.env` 中的 `CONSOLE_ADMIN_TOKEN`
  （本地对应 `backend/config/rilapay.env`，已加入 `.gitignore`，不入库）
- 请求鉴权：控制台所有接口位于 `/api/console/**`，必须携带请求头 `X-Console-Token`；
  服务端未配置 `CONSOLE_ADMIN_TOKEN` 时接口全部返回 503（fail-closed）。
- 与商户 API 隔离：`/api/console/**` 不在 `/v1/**` 下，不走 `X-Timestamp` + `X-Nonce` + 请求签名体系。

令牌轮换：修改 `backend/config/rilapay.env` 的 `CONSOLE_ADMIN_TOKEN` 后执行

```bash
bash backend/deploy/tencent/deploy.sh --sync-config
# 然后在服务器重启服务（或直接执行 --sync-config --full 发布）
```

## 2. 功能页面

| 页面 | 路由 | 能力 |
| --- | --- | --- |
| 登录 | `#/login` | 校验并保存访问令牌到浏览器 localStorage |
| 运营总览 | `#/` | 实收/退款/净入账/订单数、近 7 日资金趋势、订单状态分布、分渠道资金卡片、最近订单/退款/告警；每 15 秒自动刷新 |
| 交易订单 | `#/orders` | 关键词/渠道/模式/场景/状态/日期筛选与分页；新建测试订单、批量下单（1~20 笔）；订单详情抽屉 |
| 退款管理 | `#/refunds` | 退款单列表与筛选、向渠道刷新退款结果、失败/已申请退款单重试 |
| 资金明细 | `#/ledger` | 收款/退款逐笔流水、按渠道模式汇总、近 7 日趋势、导出 CSV |
| 对账中心 | `#/recon` | 发起对账（账单日/渠道/类型/强制重跑）、任务列表与轮询、差异明细、账单元数据与 CSV 下载 |
| 回调与事件 | `#/events` | 平台回调原始报文与验签/处理状态、出站事件投递队列、告警记录 |
| 测试与沙箱 | `#/sandbox` | 支付宝沙箱下单、批量下单、MOCK 渠道一键闭环测试、今日 MOCK 账单对账验证 |
| 系统与渠道 | `#/system` | 渠道模式/缺失配置/场景能力矩阵、进程指标快照、回调与探针地址 |

### 2.1 订单详情抽屉

点击任意订单行打开，支持：

- **刷新查单**：`POST /api/console/orders/{outTradeNo}/query?refresh=true`（向渠道查询，P2）
- **强制同步**：`POST /api/console/orders/{outTradeNo}/sync`
- **关闭订单**：`POST /api/console/orders/{outTradeNo}/close`
- **支付参数展示**：
  - 支付宝 APP：`orderStr` 复制；
  - 支付宝 H5：在新窗口打开 `formHtml` 自动提交表单；
  - 支付宝当面付 / MOCK 扫码：`qrCode`/`codeUrl` 生成二维码并展示链接；
  - 微信 MOCK APP：展示 appId/prepayId/sign 等参数与完整 `channelParams` JSON。
- **MOCK 模拟收银台**（仅 `channelMode=MOCK` 可用，真实/沙箱渠道不可伪造）：
  模拟支付成功、支付成功但不发回调、连续投递 3 次回调、关单后补发成功回调、用户放弃支付、
  下一次退款模拟失败。
- **沙箱支付引导**：`channelMode=SANDBOX` 时提示需使用「支付宝客户端沙箱版」+ 沙箱买家账号付款，
  支付中订单每 4 秒自动轮询本地状态。
- **退款**：发起全额/部分退款（金额按元输入，服务端按分存储；快捷「全额剩余」「退一半」），
  查看退款记录，刷新退款状态，重试失败退款。
- **链路记录**：出站事件时间线、回调通知原文、关联告警。
- 基础信息：商品、时间、渠道交易号、AppId、clientIp、attach、closeReason 等。

### 2.2 资金口径

- **实收**：已支付订单 `paidAmount` 之和（`paidAmount > 0`）。
- **已退**：退款单状态 `SUCCESS` 的 `refundAmount` 之和。
- **退款中**：退款单状态 `APPLIED / PROCESSING` 的金额之和。
- **净入账**：实收 − 已退（成功）。
- 所有汇总都按渠道模式拆分：`REAL` 真实资金 / `SANDBOX` 沙箱虚拟 / `MOCK` 模拟，界面会明确标注，不会把虚拟资金混同为真实入账。

### 2.3 沙箱与模拟的边界

- 支付宝 `SANDBOX` 渠道的订单必须经支付宝沙箱网关完成支付（沙箱版支付宝 + 沙箱买家账号），
  控制台**不会**提供任何「直接把沙箱订单置为已支付」的入口。
- MOCK 渠道的模拟动作只操作本系统内的模拟平台账本（`MockChannelAdapter`），按真实签名报文回调，
  仅用于验证支付/退款/幂等/关单后到账/对账全链路。

## 3. 前端工程（`console/`）

技术栈：Vue 3（`<script setup>`）+ Vue Router（hash 路由）+ Vite，无 UI 组件库依赖。

```bash
cd console
npm install
npm run dev      # 本地开发 http://localhost:5173/console/ ，/api 代理到 127.0.0.1:8080
npm run build    # 产物输出到 backend/src/main/resources/static/console/，随 JAR 一起发布
```

发布流程：

```bash
cd console && npm run build && cd ..
bash backend/deploy/tencent/deploy.sh --sync-config --full
```

- 路由使用 hash 模式（`#/orders`），无需 Nginx fallback 配置。
- 入口 `index.html` 由 `ConsoleCacheFilter` 设置 `Cache-Control: no-store`，避免发布后旧 HTML 引用已删除的旧哈希 JS；
  `assets/*` 文件名带内容哈希，可正常缓存。
- 入口 `/console`、`/console/` 由 `ConsolePageController` 转发到 `index.html`。

## 4. 后端接口清单（`/api/console`，需 `X-Console-Token`）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/session` | 服务时间、公网地址、渠道模式汇总 |
| GET | `/overview` | 资金汇总、渠道运行态、能力矩阵、最近订单/退款/告警、指标、近 7 日趋势 |
| GET | `/capabilities` | 渠道/场景能力（复用 `CapabilityService`） |
| GET | `/metrics` | 进程内指标计数 |
| GET | `/alerts` | 最近告警 |
| GET | `/orders` | 订单分页筛选（keyword/channel/status/mode/scene/dateFrom/dateTo/pageNo/pageSize；`status=PENDING` 匹配 INIT+PAYING） |
| GET | `/orders/{outTradeNo}` | 订单详情（含退款、出站事件、回调通知、告警） |
| POST | `/orders` | 控制台测试下单（自动生成单号，金额单位：分） |
| POST | `/orders/batch` | 批量下单 1~20 笔 |
| POST | `/orders/{outTradeNo}/query?refresh=true` | 查单（P2 刷新） |
| POST | `/orders/{outTradeNo}/sync` | 强制同步 |
| POST | `/orders/{outTradeNo}/close` | 关单 |
| GET | `/refunds` | 退款分页筛选 |
| POST | `/refunds` | 发起退款（自动生成退款单号） |
| POST | `/refunds/{outRefundNo}/query?refresh=true` | 刷新退款 |
| POST | `/refunds/{outRefundNo}/retry` | 重试退款 |
| GET | `/recons` | 对账任务列表（可按 billDate 过滤） |
| POST | `/recons` | 发起对账 |
| GET | `/recons/{taskId}` | 任务详情 + 差异明细 |
| GET | `/statements` | 账单文件元数据 |
| GET | `/statements/{billDate}/download` | 下载账单 CSV |
| GET | `/events` | 回调通知 + 出站事件 + 告警 |
| GET | `/ledger` | 资金流水分页 + 汇总 + 趋势 |
| GET | `/ledger/export` | 导出资金流水 CSV |
| POST | `/mock/action` | MOCK 渠道模拟收银台动作（真实/沙箱渠道拒绝） |
| POST | `/mock/refund-fail` | 注入下一次 MOCK 退款失败 |

## 5. 安全说明

- 控制台令牌只保存在服务端环境变量和浏览器 localStorage，不写入前端构建产物，不入库。
- 控制台接口不经过商户 API 限流器（`/v1/**` 专属），请妥善保管令牌；接口已统一校验令牌。
- 静态页面本身不含敏感数据，所有数据接口均需令牌。
