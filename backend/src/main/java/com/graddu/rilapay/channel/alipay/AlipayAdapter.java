package com.graddu.rilapay.channel.alipay;

import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayDataDataserviceBillDownloadurlQueryModel;
import com.alipay.api.domain.AlipayTradeAppPayModel;
import com.alipay.api.domain.AlipayTradeCloseModel;
import com.alipay.api.domain.AlipayTradeFastpayRefundQueryModel;
import com.alipay.api.domain.AlipayTradePrecreateModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.domain.AlipayTradeRefundModel;
import com.alipay.api.domain.AlipayTradeWapPayModel;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.AlipayDataDataserviceBillDownloadurlQueryRequest;
import com.alipay.api.request.AlipayTradeAppPayRequest;
import com.alipay.api.request.AlipayTradeCloseRequest;
import com.alipay.api.request.AlipayTradeFastpayRefundQueryRequest;
import com.alipay.api.request.AlipayTradePrecreateRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.request.AlipayTradeWapPayRequest;
import com.alipay.api.response.AlipayDataDataserviceBillDownloadurlQueryResponse;
import com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse;
import com.alipay.api.response.AlipayTradePrecreateResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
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
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.enums.EventType;
import com.graddu.rilapay.domain.enums.NextAction;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.enums.Scene;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 支付宝开放平台适配器：签名/验签/表单生成交给官方 SDK（alipay-sdk-java）。
 * 金额单位「元」与本系统「分」的转换只发生在本类。
 */
@Slf4j
public class AlipayAdapter implements PaymentChannelAdapter {

    private static final String PROD_GATEWAY = "https://openapi.alipay.com/gateway.do";
    private static final String SANDBOX_GATEWAY = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";

    private final RilapayProperties.Alipay cfg;
    private final AlipayClient client;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public AlipayAdapter(RilapayProperties properties) {
        this.cfg = properties.getAlipay();
        this.client = new DefaultAlipayClient(gatewayUrl(), cfg.getAppId(),
                Crypto.readKeyText(choose(cfg.getAppPrivateKey(), cfg.getAppPrivateKeyPath())),
                "json", "utf-8", publicKeyText(), "RSA2");
    }

    /**
     * 沙箱开关必须真正生效：ALIPAY_SANDBOX=true 时强制走沙箱网关，
     * 否则「改了开关但网关没变」会拿沙箱的 appid/密钥去请求生产环境，返回 isv.invalid-app-id。
     */
    private String gatewayUrl() {
        if (cfg.isSandbox()) {
            return SANDBOX_GATEWAY;
        }
        return notBlank(cfg.getGatewayUrl()) ? cfg.getGatewayUrl() : PROD_GATEWAY;
    }

    /** 支付宝公钥：既支持「纯 Base64 单行」，也支持「PEM 文件路径」，统一归一化为纯 Base64。 */
    private String publicKeyText() {
        return Crypto.readKeyText(parsePublicKey());
    }

    private String parsePublicKey() {
        return cfg.getAlipayPublicKey() != null && !cfg.getAlipayPublicKey().isBlank()
                ? cfg.getAlipayPublicKey() : cfg.getAlipayPublicKeyPath();
    }

    private String choose(String inline, String path) {
        return inline != null && !inline.isBlank() ? inline : path;
    }

    @Override
    public Channel channel() {
        return Channel.ALIPAY;
    }

    @Override
    public ChannelMode mode() {
        // 沙箱与真实必须可区分：沙箱接口真实、资金虚拟，不能报成 REAL
        return cfg.isSandbox() ? ChannelMode.SANDBOX : ChannelMode.REAL;
    }

    @Override
    public ChannelCapability capability() {
        List<SceneCapability> scenes = new ArrayList<>();
        scenes.add(new SceneCapability(Scene.APP, true, "APP 支付", 1L, 100_000_000L, List.of(), true, null, null));
        scenes.add(new SceneCapability(Scene.H5, true, "手机网站支付", 1L, 100_000_000L, List.of(), true, null, null));
        scenes.add(new SceneCapability(Scene.NATIVE, true, "当面付", 1L, 100_000_000L, List.of(), true, null, null));
        // 支付宝 JSAPI/小程序需 buyer_id 或小程序 appid，按 30004 显式暴露，不静默失败
        scenes.add(new SceneCapability(Scene.JSAPI, false, "支付宝 JSAPI 支付", 1L, 100_000_000L, List.of(),
                true, ApiCode.CHANNEL_NOT_OPENED.code(), "需单独签约并补充 buyer_id"));
        scenes.add(new SceneCapability(Scene.MINI_PROGRAM, false, "支付宝小程序支付", 1L, 100_000_000L, List.of(),
                true, ApiCode.CHANNEL_NOT_OPENED.code(), "需支付宝小程序 appid 与小程序支付签约"));
        return new ChannelCapability(Channel.ALIPAY, mode(), true, null,
                cfg.isSandbox() ? "官方沙箱环境：走支付宝沙箱网关，接口与回调真实，但资金虚拟、不进入对公账户" : null,
                scenes);
    }

    @Override
    public PrepayResult prepay(PrepayCommand command) {
        try {
            return switch (command.scene()) {
                case APP -> appPrepay(command);
                case H5 -> wapPrepay(command);
                case NATIVE -> precreate(command);
                case JSAPI, MINI_PROGRAM -> throw new ChannelException(ChannelError.of(
                        ApiCode.CHANNEL_NOT_OPENED, "PRODUCT_NOT_SIGNED",
                        "支付宝 JSAPI/小程序支付未签约或缺少 buyer_id，请改用 APP/H5/当面付"));
            };
        } catch (ChannelException e) {
            throw e;
        } catch (AlipayApiException e) {
            throw mapException(e, "下单");
        }
    }

    private PrepayResult appPrepay(PrepayCommand command) throws AlipayApiException {
        AlipayTradeAppPayRequest request = new AlipayTradeAppPayRequest();
        request.setNotifyUrl(notBlank(command.notifyUrl()) ? command.notifyUrl() : cfg.getNotifyUrl());
        AlipayTradeAppPayModel model = new AlipayTradeAppPayModel();
        model.setOutTradeNo(command.outTradeNo());
        model.setTotalAmount(yuan(command.amount()));
        model.setSubject(subject(command));
        model.setBody(command.description());
        model.setProductCode("QUICK_MSECURITY_PAY");
        model.setTimeExpire(Times.alipayDateTime(command.expireAt()));
        model.setPassbackParams(encodePassback(command.attach()));
        request.setBizModel(model);
        String orderStr = client.sdkExecute(request).getBody();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("orderStr", orderStr);
        return new PrepayResult(NextAction.SDK, params, null, null);
    }

    private PrepayResult wapPrepay(PrepayCommand command) throws AlipayApiException {
        AlipayTradeWapPayRequest request = new AlipayTradeWapPayRequest();
        request.setNotifyUrl(notBlank(command.notifyUrl()) ? command.notifyUrl() : cfg.getNotifyUrl());
        String returnUrl = notBlank(command.returnUrl()) ? command.returnUrl() : cfg.getWapReturnUrl();
        if (notBlank(returnUrl)) {
            request.setReturnUrl(returnUrl);
        }
        AlipayTradeWapPayModel model = new AlipayTradeWapPayModel();
        model.setOutTradeNo(command.outTradeNo());
        model.setTotalAmount(yuan(command.amount()));
        model.setSubject(subject(command));
        model.setBody(command.description());
        model.setProductCode("QUICK_WAP_WAY");
        model.setTimeExpire(Times.alipayDateTime(command.expireAt()));
        model.setPassbackParams(encodePassback(command.attach()));
        request.setBizModel(model);
        String formHtml = client.pageExecute(request).getBody();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("formHtml", formHtml);
        return new PrepayResult(NextAction.WAP_FORM, params, null, null);
    }

    private PrepayResult precreate(PrepayCommand command) throws AlipayApiException {
        AlipayTradePrecreateRequest request = new AlipayTradePrecreateRequest();
        request.setNotifyUrl(notBlank(command.notifyUrl()) ? command.notifyUrl() : cfg.getNotifyUrl());
        AlipayTradePrecreateModel model = new AlipayTradePrecreateModel();
        model.setOutTradeNo(command.outTradeNo());
        model.setTotalAmount(yuan(command.amount()));
        model.setSubject(subject(command));
        model.setBody(command.description());
        model.setTimeExpire(Times.alipayDateTime(command.expireAt()));
        request.setBizModel(model);
        AlipayTradePrecreateResponse response = client.execute(request);
        ensureSuccess(response.getCode(), response.getSubCode(), response.getSubMsg(), response.getMsg());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("qrCode", response.getQrCode());
        return new PrepayResult(NextAction.QRCODE, params, null, null);
    }

    public QueryResult query(QueryCommand command) {
        try {
            AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
            AlipayTradeQueryModel model = new AlipayTradeQueryModel();
            model.setOutTradeNo(command.outTradeNo());
            request.setBizModel(model);
            AlipayTradeQueryResponse response = client.execute(request);
            if ("40004".equals(response.getCode()) && "ACQ.TRADE_NOT_EXIST".equals(response.getSubCode())) {
                return QueryResult.notPaid("TRADE_NOT_EXIST");
            }
            ensureSuccess(response.getCode(), response.getSubCode(), response.getSubMsg(), response.getMsg());
            String status = response.getTradeStatus();
            boolean paid = "TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status);
            boolean closed = "TRADE_CLOSED".equals(status);
            long paidAmount = paid ? cents(response.getTotalAmount()) : 0L;
            Instant paidAt = paid && response.getSendPayDate() != null
                    ? response.getSendPayDate().toInstant() : null;
            return new QueryResult(paid, closed, response.getTradeNo(), paidAmount, paidAt, status,
                    Json.toJson(response.getBody()));
        } catch (ChannelException e) {
            throw e;
        } catch (AlipayApiException e) {
            throw mapException(e, "查单");
        }
    }

    public CloseResult close(QueryCommand command) {
        try {
            AlipayTradeCloseRequest request = new AlipayTradeCloseRequest();
            AlipayTradeCloseModel model = new AlipayTradeCloseModel();
            model.setOutTradeNo(command.outTradeNo());
            request.setBizModel(model);
            var response = client.execute(request);
            ensureSuccess(response.getCode(), response.getSubCode(), response.getSubMsg(), response.getMsg());
            return new CloseResult(true, "TRADE_CLOSED");
        } catch (ChannelException e) {
            throw e;
        } catch (AlipayApiException e) {
            throw mapException(e, "关单");
        }
    }

    public RefundResult refund(RefundCommand command) {
        try {
            AlipayTradeRefundRequest request = new AlipayTradeRefundRequest();
            AlipayTradeRefundModel model = new AlipayTradeRefundModel();
            model.setOutTradeNo(command.outTradeNo());
            model.setOutRequestNo(command.outRefundNo());
            model.setRefundAmount(yuan(command.refundAmount()));
            model.setRefundReason(command.reason());
            request.setBizModel(model);
            AlipayTradeRefundResponse response = client.execute(request);
            ensureSuccess(response.getCode(), response.getSubCode(), response.getSubMsg(), response.getMsg());
            boolean fundChanged = "Y".equals(response.getFundChange());
            return new RefundResult(fundChanged ? RefundStatus.SUCCESS : RefundStatus.PROCESSING,
                    response.getTradeNo(), response.getGmtRefundPay() == null ? null : response.getGmtRefundPay().toInstant(),
                    response.getFundChange(), response.getBody());
        } catch (ChannelException e) {
            throw e;
        } catch (AlipayApiException e) {
            throw mapException(e, "退款");
        }
    }

    public RefundQueryResult queryRefund(RefundQueryCommand command) {
        try {
            AlipayTradeFastpayRefundQueryRequest request = new AlipayTradeFastpayRefundQueryRequest();
            AlipayTradeFastpayRefundQueryModel model = new AlipayTradeFastpayRefundQueryModel();
            model.setOutTradeNo(command.outTradeNo());
            model.setOutRequestNo(command.outRefundNo());
            request.setBizModel(model);
            AlipayTradeFastpayRefundQueryResponse response = client.execute(request);
            ensureSuccess(response.getCode(), response.getSubCode(), response.getSubMsg(), response.getMsg());
            String status = response.getRefundStatus();
            RefundStatus mapped = switch (status == null ? "" : status) {
                case "REFUND_SUCCESS" -> RefundStatus.SUCCESS;
                case "REFUND_CLOSED" -> RefundStatus.CLOSED;
                default -> RefundStatus.PROCESSING;
            };
            return new RefundQueryResult(mapped, response.getTradeNo(), cents(response.getRefundAmount()),
                    response.getGmtRefundPay() == null ? null : response.getGmtRefundPay().toInstant(), status);
        } catch (ChannelException e) {
            throw e;
        } catch (AlipayApiException e) {
            throw mapException(e, "退款查询");
        }
    }

    public NotifyResult parseNotify(Map<String, String> headers, String body, String contentType) {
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
        try {
            boolean verified = AlipaySignature.rsaCheckV1(params, publicKeyText(), "utf-8", "RSA2");
            if (!verified) {
                throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "SIGN_ERROR", "支付宝回调验签失败"));
            }
        } catch (AlipayApiException e) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "SIGN_ERROR", e.getMessage()));
        }
        if (notBlank(cfg.getAppId()) && !cfg.getAppId().equals(params.get("app_id"))) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "APPID_MISMATCH", "app_id 与配置不一致"));
        }
        String tradeStatus = params.getOrDefault("trade_status", "");
        boolean refund = notBlank(params.get("refund_fee"));
        long total = cents(params.getOrDefault("total_amount", "0"));
        String dedupeSource = params.getOrDefault("out_trade_no", "") + "|" + tradeStatus + "|"
                + params.getOrDefault("notify_time", "") + "|" + params.getOrDefault("out_biz_no", "");
        String eventId = "ALI-" + Crypto.sha256Hex(dedupeSource).substring(0, 24);
        if (refund) {
            // 支付宝退款成功通知：部分退款 trade_status=TRADE_SUCCESS，全额退款 trade_status=TRADE_CLOSED。
            // 官方字段语义（FAQ 05osvb 2.12）：send_back_fee=本笔实际退款额，refund_fee=该交易累计总退款额。
            // 退款单金额校验必须拿「本笔」：多笔部分退款时第 2 笔起累计值会大于单笔退款单，
            // 若误用 refund_fee 会把正常回调判成 AMOUNT_MISMATCH，重试到 DEAD。
            long refundFee = refundAmountOf(params);
            EventType type = refundFee > 0 ? EventType.REFUND_SUCCEEDED : EventType.REFUND_FAILED;
            return new NotifyResult(eventId, tradeStatus, type, params.get("out_trade_no"),
                    params.get("out_biz_no"), params.get("trade_no"), null, total,
                    refundFee, Instant.now(), null, null, tradeStatus, Json.toJson(params));
        }
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            return new NotifyResult(eventId, tradeStatus, null, params.get("out_trade_no"), null,
                    params.get("trade_no"), null, total, 0L, Instant.now(), null, null, tradeStatus, Json.toJson(params));
        }
        return new NotifyResult(eventId, tradeStatus, EventType.PAYMENT_SUCCEEDED, params.get("out_trade_no"),
                null, params.get("trade_no"), null, total, 0L, Instant.now(), "BALANCE", null, tradeStatus,
                Json.toJson(params));
    }

    public BillResult downloadBill(BillCommand command) {
        try {
            AlipayDataDataserviceBillDownloadurlQueryRequest request =
                    new AlipayDataDataserviceBillDownloadurlQueryRequest();
            AlipayDataDataserviceBillDownloadurlQueryModel model =
                    new AlipayDataDataserviceBillDownloadurlQueryModel();
            model.setBillType("trade");
            model.setBillDate(command.billDate().toString());
            request.setBizModel(model);
            AlipayDataDataserviceBillDownloadurlQueryResponse response = client.execute(request);
            ensureSuccess(response.getCode(), response.getSubCode(), response.getSubMsg(), response.getMsg());
            if (!notBlank(response.getBillDownloadUrl())) {
                throw new ChannelException(ChannelError.of(ApiCode.BILL_NOT_READY, "BILL_NOT_READY", "支付宝账单尚未生成"));
            }
            HttpResponse<byte[]> download = httpClient.send(
                    HttpRequest.newBuilder(URI.create(response.getBillDownloadUrl()))
                            .timeout(Duration.ofSeconds(60)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            byte[] raw = download.body();
            byte[] content = unzip(raw);
            String fileName = "alipay-" + command.billDate() + ".csv";
            return new BillResult(command.billDate(), Channel.ALIPAY, command.billType(), fileName, content,
                    Crypto.sha256Hex(content), "text/csv; charset=utf-8", response.getBillDownloadUrl());
        } catch (ChannelException e) {
            throw e;
        } catch (AlipayApiException e) {
            throw mapException(e, "账单下载");
        } catch (Exception e) {
            throw new ChannelException(ChannelError.of(ApiCode.RECON_FAILED, "BILL_DOWNLOAD_FAIL", e.getMessage()));
        }
    }

    private byte[] unzip(byte[] raw) throws Exception {
        if (raw.length < 2 || raw[0] != 'P' || raw[1] != 'K') {
            return raw;
        }
        try (InputStream in = new ByteArrayInputStream(raw); ZipInputStream zip = new ZipInputStream(in, StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getNextEntry();
            if (entry == null) {
                return raw;
            }
            return zip.readAllBytes();
        }
    }

    private void ensureSuccess(String code, String subCode, String subMsg, String msg) {
        if ("10000".equals(code)) {
            return;
        }
        throw new ChannelException(ChannelError.of(mapCode(subCode, code),
                subCode != null ? subCode : code, subMsg != null ? subMsg : msg));
    }

    private ApiCode mapCode(String subCode, String code) {
        if (subCode == null) {
            return "40004".equals(code) ? ApiCode.CHANNEL_FAILED : ApiCode.CHANNEL_FAILED;
        }
        if (subCode.contains("TRADE_NOT_EXIST") || subCode.contains("ORDER_NOT_EXIST")) {
            return ApiCode.ORDER_NOT_FOUND;
        }
        if (subCode.contains("TRADE_HAS_SUCCESS")) {
            return ApiCode.ORDER_PAID;
        }
        if (subCode.contains("BUYER_BALANCE_NOT_ENOUGH") || subCode.contains("BALANCE")) {
            return ApiCode.CHANNEL_FAILED;
        }
        if (subCode.contains("PERMISSION") || subCode.contains("PRODUCT")) {
            return ApiCode.CHANNEL_NOT_OPENED;
        }
        if (subCode.contains("SIGN") || subCode.contains("CERT")) {
            return ApiCode.CHANNEL_SIGN_ERROR;
        }
        return ApiCode.CHANNEL_FAILED;
    }

    @Override
    public String notifySuccessBody() {
        return "success";
    }

    @Override
    public String notifyFailBody(String message) {
        return "fail";
    }

    private ChannelException mapException(AlipayApiException e, String action) {
        return classifyException(e.getMessage(), action);
    }

    /**
     * 把 SDK 原始异常文本分类为带熔断标记的渠道错误（供单测直接覆盖）。
     *
     * 关键顺序：网关级瞬时错误必须先于超时/签名判断。支付宝沙箱网关不稳时会返回
     * 「504 Gateway Time-out」或一整页 HTML 错误页，这类是基础设施抖动，不是渠道不可用；
     * 若按普通失败计数，连续 5 次就会踢开熔断并向所有下单请求返回 50002。
     */
    static ChannelException classifyException(String rawMessage, String action) {
        String message = rawMessage == null ? "" : rawMessage;
        String lower = message.toLowerCase(Locale.ROOT);
        if (isGatewayTransient(message)) {
            log.warn("支付宝{}遇到网关瞬时错误（不计入熔断）: {}", action, message);
            return new ChannelException(ChannelError.transientOf(ApiCode.CHANNEL_TIMEOUT,
                    "GATEWAY_TRANSIENT", action + "网关瞬时错误: " + message));
        }
        if (lower.contains("timeout") || lower.contains("timed out")) {
            return new ChannelException(ChannelError.of(ApiCode.CHANNEL_TIMEOUT, "TIMEOUT", action + "超时"));
        }
        log.warn("支付宝{}异常: {}", action, message);
        // 签名/证书必须精确匹配：原先 message.contains("sign") 会把含 "sign" 子串的
        // 网关文本（design/signal/assignment…）误判成签名错误，掩盖真实故障。
        if (lower.contains("invalid-signature") || lower.contains("invalid signature")
                || lower.contains("check sign") || lower.contains("sign error")
                || lower.contains("signature error") || lower.contains("certificate")
                || lower.contains("invalid cert") || lower.contains("cert error")) {
            return new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "SIGN_ERROR", message));
        }
        return new ChannelException(ChannelError.of(ApiCode.CHANNEL_FAILED, "UNKNOWN", message));
    }

    /** 网关级瞬时错误：HTTP 5xx、网关超时文案、网关返回的 HTML 错误页。 */
    static boolean isGatewayTransient(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("gateway time-out") || lower.contains("gateway timeout")
                || lower.contains("bad gateway") || lower.contains("service unavailable")
                || lower.contains("<html") || lower.contains("<!doctype html")) {
            return true;
        }
        return HTTP_5XX.matcher(message).find();
    }

    private static final Pattern HTTP_5XX = Pattern.compile("(?<![0-9])5[0-2][0-9](?![0-9])");

    private String subject(PrepayCommand command) {
        String text = notBlank(command.subject()) ? command.subject() : command.outTradeNo();
        // 支付宝文档：subject 不可使用特殊字符（/ = & 等），否则下单报参数非法。
        // 用户输入（Android 有标题输入框）可能带这些字符，这里统一替换为空格并压缩。
        text = text.replaceAll("[&=/?<>\"'\\\\|%#+\\r\\n\\t]", " ").replaceAll("\\s{2,}", " ").trim();
        if (text.isEmpty()) {
            text = command.outTradeNo();
        }
        return text.length() > 127 ? text.substring(0, 127) : text;
    }

    /** 支付宝 passback_params 要求：必须先 UrlEncode 才能发送，否则回传值会被截断或解析错。 */
    private String encodePassback(String raw) {
        return notBlank(raw) ? URLEncoder.encode(raw, StandardCharsets.UTF_8) : null;
    }

    private String yuan(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    /**
     * 退款回调的「本笔退款额」：优先 send_back_fee（本次实际退款），
     * 缺省时才回退 refund_fee（累计总退款额，边沿情况下支付宝只给这个字段）。
     * 单测直接覆盖本方法，避免依赖真实支付宝回调构造签名报文。
     */
    static long refundAmountOf(Map<String, String> params) {
        String perRefund = params.get("send_back_fee");
        String cumulative = params.get("refund_fee");
        String raw = perRefund != null && !perRefund.isBlank() ? perRefund
                : (cumulative != null && !cumulative.isBlank() ? cumulative : null);
        return raw == null ? 0L : new BigDecimal(raw).movePointRight(2).longValueExact();
    }

    private long cents(String yuan) {
        if (!notBlank(yuan)) {
            return 0L;
        }
        return new BigDecimal(yuan).movePointRight(2).longValueExact();
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
