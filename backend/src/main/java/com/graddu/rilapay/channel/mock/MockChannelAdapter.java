package com.graddu.rilapay.channel.mock;

import com.graddu.rilapay.channel.ChannelError;
import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.channel.model.BillCommand;
import com.graddu.rilapay.channel.model.BillResult;
import com.graddu.rilapay.channel.model.ChannelCapability;
import com.graddu.rilapay.channel.model.CloseResult;
import com.graddu.rilapay.channel.model.NotifyResult;
import com.graddu.rilapay.channel.model.PrepayCommand;
import com.graddu.rilapay.channel.model.PrepayResult;
import com.graddu.rilapay.channel.model.QueryCommand;
import com.graddu.rilapay.channel.model.QueryResult;
import com.graddu.rilapay.channel.model.RefundCommand;
import com.graddu.rilapay.channel.model.RefundQueryCommand;
import com.graddu.rilapay.channel.model.RefundQueryResult;
import com.graddu.rilapay.channel.model.RefundResult;
import com.graddu.rilapay.channel.model.SceneCapability;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.Crypto;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.LocalServerAddress;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.enums.EventType;
import com.graddu.rilapay.domain.enums.NextAction;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.enums.Scene;
import com.google.gson.JsonObject;
import lombok.extern.slf4j.Slf4j;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 模拟渠道适配器：对外行为（channelParams 结构、回调报文、账单格式）与真实渠道一致，
 * 但不产生真实资金，也不需要任何商户密钥。
 */
@Slf4j
public class MockChannelAdapter implements PaymentChannelAdapter {

    private final Channel channel;
    private final MockPlatform platform;
    private final MockLedger ledger;
    private final LocalServerAddress address;
    private final RilapayProperties properties;
    private volatile boolean failNextRefund = false;

    public MockChannelAdapter(Channel channel, MockPlatform platform, MockLedger ledger,
                              LocalServerAddress address, RilapayProperties properties) {
        this.channel = channel;
        this.platform = platform;
        this.ledger = ledger;
        this.address = address;
        this.properties = properties;
    }

    public void setFailNextRefund(boolean failNextRefund) {
        this.failNextRefund = failNextRefund;
    }

    @Override
    public Channel channel() {
        return channel;
    }

    @Override
    public ChannelMode mode() {
        return ChannelMode.MOCK;
    }

    @Override
    public ChannelCapability capability() {
        List<SceneCapability> scenes = new ArrayList<>();
        scenes.add(scene(Scene.APP, channel == Channel.WECHAT ? "APP 支付" : "APP 支付", List.of()));
        scenes.add(scene(Scene.H5, channel == Channel.WECHAT ? "H5 支付" : "手机网站支付", List.of("clientIp")));
        scenes.add(scene(Scene.JSAPI, "JSAPI 支付", List.of("openId", "appId")));
        scenes.add(scene(Scene.MINI_PROGRAM, "小程序支付", List.of("openId", "appId")));
        scenes.add(scene(Scene.NATIVE, channel == Channel.WECHAT ? "Native 支付" : "当面付", List.of()));
        return new ChannelCapability(channel, ChannelMode.MOCK, true, null,
                "MOCK 渠道：未配置真实商户参数，仅用于联调，不产生真实资金", scenes);
    }

    private SceneCapability scene(Scene scene, String productName, List<String> requiredFields) {
        return new SceneCapability(scene, true, productName, 1L, 100_000_000L, requiredFields, true, null, null);
    }

    @Override
    public PrepayResult prepay(PrepayCommand command) {
        sleep();
        MockLedger.Entry entry = ledger.ensure(channel, command.outTradeNo(), command.scene().name(), command.amount());
        String cashierUrl = cashierUrl(command.outTradeNo(), command.amount(), command.scene());
        Map<String, Object> params = new LinkedHashMap<>();
        NextAction nextAction;

        switch (command.scene()) {
            case APP -> {
                nextAction = NextAction.SDK;
                if (channel == Channel.WECHAT) {
                    params.put("appId", MockPlatform.WECHAT_APP_ID);
                    params.put("partnerId", MockPlatform.WECHAT_MCH_ID);
                    params.put("prepayId", "wx_mock_" + command.outTradeNo());
                    params.put("package", "Sign=WXPay");
                    params.put("nonceStr", Crypto.sha256Hex(command.outTradeNo()).substring(0, 32));
                    params.put("timeStamp", String.valueOf(Instant.now().getEpochSecond()));
                    params.put("sign", "MOCK_SIGN_" + command.outTradeNo());
                    params.put("_cashierUrl", cashierUrl);
                } else {
                    params.put("orderStr", "mock_orderStr&out_trade_no=" + command.outTradeNo()
                            + "&total_amount=" + platform.yuan(command.amount()));
                    params.put("_cashierUrl", cashierUrl);
                }
            }
            case H5 -> {
                nextAction = NextAction.REDIRECT;
                if (channel == Channel.WECHAT) {
                    params.put("h5Url", cashierUrl);
                } else {
                    params.put("redirectUrl", cashierUrl);
                    params.put("formHtml", "<form id=\"mockWapForm\" action=\"" + cashierUrl + "\" method=\"get\"></form>");
                }
            }
            case NATIVE -> {
                nextAction = NextAction.QRCODE;
                params.put(channel == Channel.WECHAT ? "codeUrl" : "qrCode", cashierUrl);
            }
            default -> {
                nextAction = NextAction.SDK;
                if (channel == Channel.WECHAT) {
                    params.put("appId", MockPlatform.WECHAT_APP_ID);
                    params.put("timeStamp", String.valueOf(Instant.now().getEpochSecond()));
                    params.put("nonceStr", Crypto.sha256Hex(command.outTradeNo()).substring(0, 32));
                    params.put("package", "prepay_id=wx_mock_" + command.outTradeNo());
                    params.put("signType", "RSA");
                    params.put("paySign", "MOCK_PAY_SIGN_" + command.outTradeNo());
                } else {
                    params.put("tradeNo", "MOCK_ALIPAY_TRADE_" + command.outTradeNo());
                }
                params.put("_cashierUrl", cashierUrl);
            }
        }
        return new PrepayResult(nextAction, params, null, "mock prepay ok");
    }

    private String cashierUrl(String outTradeNo, long amount, Scene scene) {
        return address.publicBase() + "/mock/cashier.html?channel=" + channel.name()
                + "&outTradeNo=" + URLEncoder.encode(outTradeNo, StandardCharsets.UTF_8)
                + "&amount=" + amount + "&scene=" + scene.name();
    }

    @Override
    public QueryResult query(QueryCommand command) {
        sleep();
        Optional<MockLedger.Entry> entry = ledger.find(channel, command.outTradeNo());
        if (entry.isEmpty()) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_FAILED, "ORDERNOTEXIST", "mock 渠道无此订单"));
        }
        MockLedger.Entry e = entry.get();
        boolean paid = "SUCCESS".equals(e.status) || "REFUND".equals(e.status);
        boolean closed = "CLOSED".equals(e.status);
        return new QueryResult(paid, closed, e.channelTradeNo, paid ? e.amount : 0L, e.paidAt, e.status,
                "{\"trade_state\":\"" + e.status + "\"}");
    }

    @Override
    public CloseResult close(QueryCommand command) {
        sleep();
        Optional<MockLedger.Entry> entry = ledger.find(channel, command.outTradeNo());
        if (entry.isEmpty()) {
            return new CloseResult(true, "CLOSED");
        }
        MockLedger.Entry e = entry.get();
        if ("SUCCESS".equals(e.status) || "REFUND".equals(e.status)) {
            throw new ChannelException(ChannelError.of(ApiCode.STATUS_NOT_ALLOWED, "ORDERPAID", "订单已支付，不能关单"));
        }
        ledger.markClosed(e);
        return new CloseResult(true, "CLOSED");
    }

    @Override
    public RefundResult refund(RefundCommand command) {
        sleep();
        Optional<MockLedger.Entry> entry = ledger.find(channel, command.outTradeNo());
        if (entry.isEmpty()) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_FAILED, "ORDERNOTEXIST", "mock 渠道无此订单"));
        }
        MockLedger.Entry e = entry.get();
        if (failNextRefund) {
            failNextRefund = false;
            ledger.addRefund(e, command.outRefundNo(), command.refundAmount(), "FAIL");
            MockLedger.Refund failed = ledger.findRefund(e, command.outRefundNo()).orElseThrow();
            if (channel == Channel.WECHAT) {
                JsonObject plain = new JsonObject();
                plain.addProperty("mchid", MockPlatform.WECHAT_MCH_ID);
                plain.addProperty("out_trade_no", command.outTradeNo());
                plain.addProperty("transaction_id", e.channelTradeNo);
                plain.addProperty("out_refund_no", command.outRefundNo());
                plain.addProperty("refund_id", failed.channelRefundNo());
                plain.addProperty("refund_status", "ABNORMAL");
                JsonObject amount = new JsonObject();
                amount.addProperty("total", command.totalAmount());
                amount.addProperty("refund", command.refundAmount());
                plain.add("amount", amount);
                platform.deliverWechatNotify(plain, "REFUND.ABNORMAL", "MOCK-EVT-RF-" + command.outRefundNo());
            } else {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("app_id", MockPlatform.ALIPAY_APP_ID);
                params.put("seller_id", MockPlatform.ALIPAY_SELLER_ID);
                params.put("out_trade_no", command.outTradeNo());
                params.put("trade_no", e.channelTradeNo);
                params.put("trade_status", "TRADE_CLOSED");
                params.put("total_amount", platform.yuan(command.totalAmount()));
                params.put("refund_fee", platform.yuan(command.refundAmount()));
                params.put("out_biz_no", command.outRefundNo());
                params.put("gmt_refund", platform.alipayTime(Instant.now()));
                params.put("notify_id", "MOCK-NOTIFY-RF-" + command.outRefundNo());
                params.put("notify_time", platform.alipayTime(Instant.now()));
                params.put("notify_type", "trade_status_sync");
                params.put("charset", "utf-8");
                params.put("version", "1.0");
                platform.deliverAlipayNotify(params);
            }
            return new RefundResult(RefundStatus.FAIL, failed.channelRefundNo(), null, "ABNORMAL", "mock 退款失败（演示注入）");
        }
        ledger.addRefund(e, command.outRefundNo(), command.refundAmount(), "PROCESSING");
        MockLedger.Refund refund = ledger.findRefund(e, command.outRefundNo()).orElseThrow();
        // 渠道侧账本先落成功，回调异步到达，本地状态以回调为准
        ledger.finishRefund(e, command.outRefundNo(), "SUCCESS");
        refund = ledger.findRefund(e, command.outRefundNo()).orElse(refund);
        JsonObject plain = new JsonObject();
        plain.addProperty("mchid", MockPlatform.WECHAT_MCH_ID);
        plain.addProperty("out_trade_no", command.outTradeNo());
        plain.addProperty("transaction_id", e.channelTradeNo);
        plain.addProperty("out_refund_no", command.outRefundNo());
        plain.addProperty("refund_id", refund.channelRefundNo());
        plain.addProperty("refund_status", "SUCCESS");
        plain.addProperty("success_time", Times.iso(Instant.now()));
        JsonObject amount = new JsonObject();
        amount.addProperty("total", command.totalAmount());
        amount.addProperty("refund", command.refundAmount());
        amount.addProperty("payer_total", command.totalAmount());
        amount.addProperty("payer_refund", command.refundAmount());
        plain.add("amount", amount);

        if (channel == Channel.WECHAT) {
            platform.deliverWechatNotify(plain, "REFUND.SUCCESS", "MOCK-EVT-RF-" + command.outRefundNo());
        } else {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("app_id", MockPlatform.ALIPAY_APP_ID);
            params.put("seller_id", MockPlatform.ALIPAY_SELLER_ID);
            params.put("out_trade_no", command.outTradeNo());
            params.put("trade_no", e.channelTradeNo);
            params.put("trade_status", "TRADE_SUCCESS");
            params.put("total_amount", platform.yuan(command.totalAmount()));
            params.put("refund_fee", platform.yuan(command.refundAmount()));
            params.put("out_biz_no", command.outRefundNo());
            params.put("gmt_refund", platform.alipayTime(Instant.now()));
            params.put("gmt_payment", platform.alipayTime(e.paidAt));
            params.put("notify_id", "MOCK-NOTIFY-RF-" + command.outRefundNo());
            params.put("notify_time", platform.alipayTime(Instant.now()));
            params.put("notify_type", "trade_status_sync");
            params.put("charset", "utf-8");
            params.put("version", "1.0");
            platform.deliverAlipayNotify(params);
        }
        return new RefundResult(RefundStatus.PROCESSING, refund.channelRefundNo(), null, "PROCESSING", "mock 退款受理");
    }

    @Override
    public RefundQueryResult queryRefund(RefundQueryCommand command) {
        sleep();
        Optional<MockLedger.Entry> entry = ledger.find(channel, command.outTradeNo());
        if (entry.isEmpty()) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_FAILED, "ORDERNOTEXIST", "mock 渠道无此订单"));
        }
        Optional<MockLedger.Refund> refund = ledger.findRefund(entry.get(), command.outRefundNo());
        if (refund.isEmpty()) {
            return new RefundQueryResult(RefundStatus.APPLIED, null, 0L, null, "NOTFOUND");
        }
        MockLedger.Refund r = refund.get();
        RefundStatus status = switch (r.status()) {
            case "SUCCESS" -> RefundStatus.SUCCESS;
            case "FAIL" -> RefundStatus.FAIL;
            default -> RefundStatus.PROCESSING;
        };
        return new RefundQueryResult(status, r.channelRefundNo(), r.amount(), r.refundedAt(), r.status());
    }

    @Override
    public NotifyResult parseNotify(Map<String, String> headers, String body, String contentType) {
        if (channel == Channel.WECHAT) {
            return parseWechatNotify(headers, body);
        }
        return parseAlipayNotify(body);
    }

    private NotifyResult parseWechatNotify(Map<String, String> headers, String body) {
        String signature = header(headers, "Wechatpay-Signature");
        String timestamp = header(headers, "Wechatpay-Timestamp");
        String nonce = header(headers, "Wechatpay-Nonce");
        if (signature == null || timestamp == null || nonce == null) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "MISSING_SIGN_HEADER", "缺少验签头"));
        }
        long skew = Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp));
        if (skew > 300) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "TIMESTAMP_EXPIRED", "回调时间戳超出 5 分钟"));
        }
        if (!platform.verifyWechat(timestamp, nonce, body, signature)) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "SIGN_ERROR", "回调验签失败"));
        }
        JsonObject payload = Json.parseObject(body);
        String eventType = payload.get("event_type").getAsString();
        JsonObject plain = platform.decryptWechatResource(payload.getAsJsonObject("resource"));
        EventType mapped = switch (eventType) {
            case "TRANSACTION.SUCCESS" -> EventType.PAYMENT_SUCCEEDED;
            case "REFUND.SUCCESS" -> EventType.REFUND_SUCCEEDED;
            case "REFUND.ABNORMAL", "REFUND.CLOSED" -> EventType.REFUND_FAILED;
            default -> null;
        };
        Instant occurredAt = plain.has("success_time") ? Times.parseIso(plain.get("success_time").getAsString()) : Instant.now();
        if (mapped == EventType.REFUND_SUCCEEDED || mapped == EventType.REFUND_FAILED) {
            long refundAmount = plain.getAsJsonObject("amount").get("refund").getAsLong();
            return new NotifyResult(payload.get("id").getAsString(), eventType, mapped,
                    plain.get("out_trade_no").getAsString(), plain.get("out_refund_no").getAsString(),
                    plain.get("transaction_id").getAsString(), plain.get("refund_id").getAsString(),
                    plain.getAsJsonObject("amount").get("total").getAsLong(), refundAmount,
                    occurredAt, null, null, plain.get("refund_status").getAsString(), Json.toJson(plain),
                    currencyOf(plain));
        }
        long total = plain.getAsJsonObject("amount").get("total").getAsLong();
        String openId = plain.has("payer") && plain.getAsJsonObject("payer").has("openid")
                ? plain.getAsJsonObject("payer").get("openid").getAsString() : null;
        return new NotifyResult(payload.get("id").getAsString(), eventType, mapped,
                plain.get("out_trade_no").getAsString(), null,
                plain.get("transaction_id").getAsString(), null,
                total, 0L, occurredAt, "BALANCE", openId,
                plain.get("trade_state").getAsString(), Json.toJson(plain), currencyOf(plain));
    }

    /** 渠道回调里的币种（微信 amount.currency）；缺省按 CNY 处理。 */
    private String currencyOf(JsonObject plain) {
        if (plain.has("amount") && plain.getAsJsonObject("amount").has("currency")
                && !plain.getAsJsonObject("amount").get("currency").isJsonNull()) {
            return plain.getAsJsonObject("amount").get("currency").getAsString();
        }
        return "CNY";
    }

    private NotifyResult parseAlipayNotify(String body) {
        Map<String, String> params = new HashMap<>();
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int idx = pair.indexOf('=');
            String key = URLDecoder.decode(idx < 0 ? pair : pair.substring(0, idx), StandardCharsets.UTF_8);
            String value = idx < 0 ? "" : URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
            params.put(key, value);
        }
        if (!platform.verifyAlipay(params)) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "SIGN_ERROR", "支付宝回调验签失败"));
        }
        if (!MockPlatform.ALIPAY_APP_ID.equals(params.get("app_id"))) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "APPID_MISMATCH", "app_id 不匹配"));
        }
        String tradeStatus = params.getOrDefault("trade_status", "");
        boolean refund = params.containsKey("refund_fee") && !params.get("refund_fee").isBlank();
        long total = toCents(params.getOrDefault("total_amount", "0"));
        Instant occurred = Instant.now();
        String outTradeNo = params.get("out_trade_no");
        String tradeNo = params.get("trade_no");
        String dedupeSource = outTradeNo + "|" + tradeStatus + "|" + params.getOrDefault("notify_time", "")
                + "|" + params.getOrDefault("out_biz_no", "");
        String eventId = "ALI-" + Crypto.sha256Hex(dedupeSource).substring(0, 24);
        if (refund) {
            long refundFee = toCents(params.get("refund_fee"));
            EventType type = "TRADE_SUCCESS".equals(tradeStatus) || "TRADE_FINISHED".equals(tradeStatus)
                    ? EventType.REFUND_SUCCEEDED : EventType.REFUND_FAILED;
            return new NotifyResult(eventId, tradeStatus, type, outTradeNo, params.get("out_biz_no"),
                    tradeNo, null, total, refundFee, occurred, null, null, tradeStatus, Json.toJson(params));
        }
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            return new NotifyResult(eventId, tradeStatus, null, outTradeNo, null, tradeNo, null,
                    total, 0L, occurred, null, null, tradeStatus, Json.toJson(params));
        }
        return new NotifyResult(eventId, tradeStatus, EventType.PAYMENT_SUCCEEDED, outTradeNo, null,
                tradeNo, null, total, 0L, occurred, "BALANCE", null, tradeStatus, Json.toJson(params));
    }

    private long toCents(String yuan) {
        try {
            return new java.math.BigDecimal(yuan).movePointRight(2).longValueExact();
        } catch (Exception e) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_FAILED, "AMOUNT_FORMAT", "金额格式异常: " + yuan));
        }
    }

    private String header(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    @Override
    public BillResult downloadBill(BillCommand command) {
        sleep();
        List<MockLedger.Entry> entries = ledger.paidOn(channel, command.billDate());
        StringBuilder sb = new StringBuilder();
        long totalAmount = 0;
        long refundAmount = 0;
        int recordCount = 0;
        if (channel == Channel.WECHAT) {
            sb.append("交易时间,公众账号ID,商户号,特约商户号,设备号,微信订单号,商户订单号,用户标识,交易类型,交易状态,付款银行,货币种类,")
                    .append("应结订单金额,代金券金额,微信退款单号,商户退款单号,退款金额,充值券退款金额,退款类型,退款状态,商品名称,商户数据包,手续费,费率,订单金额,申请退款金额,费率备注\n");
            for (MockLedger.Entry e : entries) {
                String refundNos = e.refunds.isEmpty() ? "" : e.refunds.get(0).outRefundNo();
                long refunded = e.refundedAmount;
                totalAmount += e.amount;
                refundAmount += refunded;
                recordCount++;
                sb.append(platform.alipayTime(e.paidAt)).append(',')
                        .append(MockPlatform.WECHAT_APP_ID).append(',')
                        .append(MockPlatform.WECHAT_MCH_ID).append(",,,")
                        .append(e.channelTradeNo).append(',')
                        .append(e.outTradeNo).append(',')
                        .append("MOCK_OPENID").append(',')
                        .append(e.scene).append(",SUCCESS,OTHERS,CNY,")
                        .append(platform.yuan(e.amount)).append(",0.00,,")
                        .append(refundNos).append(',')
                        .append(platform.yuan(refunded)).append(",0.00,,,")
                        .append("mock subject").append(",,0.06,0.60%,")
                        .append(platform.yuan(e.amount)).append(',')
                        .append(platform.yuan(refunded)).append(",\n");
            }
            sb.append("总交易单数,应结订单金额,代金券金额,退款金额,充值券退款金额\n")
                    .append(recordCount).append(',').append(platform.yuan(totalAmount))
                    .append(",0.00,").append(platform.yuan(refundAmount)).append(",0.00\n");
        } else {
            sb.append("#支付宝业务明细查询\n");
            sb.append("#账号:[").append(MockPlatform.ALIPAY_SELLER_ID).append("]\n");
            sb.append("#起始日期:[").append(command.billDate()).append(" 00:00:00] 终止日期:[")
                    .append(command.billDate()).append(" 23:59:59]\n");
            sb.append("#-------------------------------------\n");
            sb.append("商户订单号,支付宝交易号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,")
                    .append("订单金额（元）,商家实收（元）,支付宝红包（元）,集分宝（元）,支付宝优惠（元）,商家优惠（元）,券核销金额（元）,券名称,")
                    .append("商家红包消费金额（元）,卡消费金额（元）,退款批次号/请求号,服务费（元）,分润（元）,备注\n");
            for (MockLedger.Entry e : entries) {
                totalAmount += e.amount;
                refundAmount += e.refundedAmount;
                recordCount++;
                sb.append(e.outTradeNo).append(',')
                        .append(e.channelTradeNo).append(',')
                        .append(e.scene).append(',')
                        .append("mock subject").append(',')
                        .append(platform.alipayTime(e.createdAt)).append(',')
                        .append(platform.alipayTime(e.paidAt)).append(",,,,,mock@alipay.com,")
                        .append(platform.yuan(e.amount)).append(',')
                        .append(platform.yuan(e.amount)).append(",0.00,0.00,0.00,0.00,0.00,,0.00,0.00,")
                        .append(e.refunds.isEmpty() ? "" : e.refunds.get(0).outRefundNo()).append(',')
                        .append("0.00,0.00,\n");
            }
            sb.append("#-------------------------------------\n");
            sb.append("#汇总：笔数=").append(recordCount)
                    .append("，订单金额=").append(platform.yuan(totalAmount))
                    .append("，退款金额=").append(platform.yuan(refundAmount)).append('\n');
        }
        byte[] content = sb.toString().getBytes(StandardCharsets.UTF_8);
        String fileName = "mock-" + channel.name().toLowerCase(Locale.ROOT) + "-" + command.billDate() + ".csv";
        return new BillResult(command.billDate(), channel, command.billType(), fileName, content,
                Crypto.sha256Hex(content), "text/csv; charset=utf-8", null);
    }

    @Override
    public String notifySuccessBody() {
        if (channel != Channel.WECHAT) {
            return "success";
        }
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", "SUCCESS");
        body.put("message", "成功");
        return Json.toJson(body);
    }

    @Override
    public String notifyFailBody(String message) {
        if (channel != Channel.WECHAT) {
            return "fail";
        }
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", "FAIL");
        body.put("message", message == null ? "" : message);
        return Json.toJson(body);
    }

    private void sleep() {
        long latency = properties.getMock().getLatencyMs();
        if (latency > 0) {
            try {
                Thread.sleep(latency + ThreadLocalRandom.current().nextLong(5));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
