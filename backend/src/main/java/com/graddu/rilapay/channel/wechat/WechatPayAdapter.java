package com.graddu.rilapay.channel.wechat;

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
import com.google.gson.JsonObject;
import com.wechat.pay.java.core.Config;
import com.wechat.pay.java.core.RSAAutoCertificateConfig;
import com.wechat.pay.java.core.RSAPublicKeyConfig;
import com.wechat.pay.java.core.notification.NotificationConfig;
import com.wechat.pay.java.core.notification.NotificationParser;
import com.wechat.pay.java.core.notification.RequestParam;
import com.wechat.pay.java.service.billdownload.BillDownloadService;
import com.wechat.pay.java.service.billdownload.model.BillType;
import com.wechat.pay.java.service.billdownload.model.GetTradeBillRequest;
import com.wechat.pay.java.service.billdownload.model.QueryBillEntity;
import com.wechat.pay.java.service.payments.app.AppServiceExtension;
import com.wechat.pay.java.service.payments.app.model.PrepayWithRequestPaymentResponse;
import com.wechat.pay.java.service.payments.h5.H5Service;
import com.wechat.pay.java.service.payments.jsapi.JsapiServiceExtension;
import com.wechat.pay.java.service.payments.model.Transaction;
import com.wechat.pay.java.service.payments.nativepay.NativePayService;
import com.wechat.pay.java.service.payments.nativepay.model.PrepayResponse;
import com.wechat.pay.java.service.refund.RefundService;
import com.wechat.pay.java.service.refund.model.AmountReq;
import com.wechat.pay.java.service.refund.model.CreateRequest;
import com.wechat.pay.java.service.refund.model.QueryByOutRefundNoRequest;
import com.wechat.pay.java.service.refund.model.Status;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 微信支付 APIv3 适配器：全部签名/验签/解密/平台证书管理交给官方 SDK（wechatpay-java）。
 */
@Slf4j
public class WechatPayAdapter implements PaymentChannelAdapter {

    private final RilapayProperties.Wechat cfg;
    private final Config config;
    private final AppServiceExtension appService;
    private final JsapiServiceExtension jsapiService;
    private final H5Service h5Service;
    private final NativePayService nativePayService;
    private final RefundService refundService;
    private final NotificationParser notificationParser;
    private final BillDownloadService billDownloadService;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public WechatPayAdapter(RilapayProperties properties) {
        this.cfg = properties.getWechat();
        this.config = buildConfig();
        this.appService = new AppServiceExtension.Builder().config(config).build();
        this.jsapiService = new JsapiServiceExtension.Builder().config(config).build();
        this.h5Service = new H5Service.Builder().config(config).build();
        this.nativePayService = new NativePayService.Builder().config(config).build();
        this.refundService = new RefundService.Builder().config(config).build();
        this.notificationParser = new NotificationParser((NotificationConfig) config);
        this.billDownloadService = new BillDownloadService.Builder().config(config).build();
    }

    private Config buildConfig() {
        if (notBlank(cfg.getPlatformPublicKeyPath()) && notBlank(cfg.getPlatformPublicKeyId())) {
            return new RSAPublicKeyConfig.Builder()
                    .merchantId(cfg.getMchId())
                    .privateKeyFromPath(cfg.getMerchantPrivateKeyPath())
                    .merchantSerialNumber(cfg.getMerchantSerialNumber())
                    .publicKeyFromPath(cfg.getPlatformPublicKeyPath())
                    .publicKeyId(cfg.getPlatformPublicKeyId())
                    .apiV3Key(cfg.getApiV3Key())
                    .build();
        }
        return new RSAAutoCertificateConfig.Builder()
                .merchantId(cfg.getMchId())
                .privateKeyFromPath(cfg.getMerchantPrivateKeyPath())
                .merchantSerialNumber(cfg.getMerchantSerialNumber())
                .apiV3Key(cfg.getApiV3Key())
                .build();
    }

    @Override
    public Channel channel() {
        return Channel.WECHAT;
    }

    @Override
    public ChannelMode mode() {
        return ChannelMode.REAL;
    }

    @Override
    public ChannelCapability capability() {
        List<SceneCapability> scenes = new ArrayList<>();
        scenes.add(new SceneCapability(Scene.APP, true, "APP 支付", 1L, 50_000_000L, List.of("appId"), true, null, null));
        scenes.add(new SceneCapability(Scene.H5, true, "H5 支付", 1L, 50_000_000L, List.of("clientIp"), true, null, null));
        scenes.add(new SceneCapability(Scene.JSAPI, true, "JSAPI 支付", 1L, 50_000_000L, List.of("openId", "appId"), true, null, null));
        scenes.add(new SceneCapability(Scene.MINI_PROGRAM, true, "小程序支付", 1L, 50_000_000L, List.of("openId", "appId"), true, null, null));
        scenes.add(new SceneCapability(Scene.NATIVE, true, "Native 支付", 1L, 50_000_000L, List.of(), true, null, null));
        return new ChannelCapability(Channel.WECHAT, ChannelMode.REAL, true, null, null, scenes);
    }

    private String appId(PrepayCommand command) {
        String appId = notBlank(command.appId()) ? command.appId() : cfg.getAppIds().get(command.scene().name());
        if (!notBlank(appId)) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_NOT_OPENED, "APPID_MISSING",
                    "场景 " + command.scene() + " 未配置 AppID（WECHAT_APP_ID_" + command.scene() + "）"));
        }
        return appId;
    }

    @Override
    public PrepayResult prepay(PrepayCommand command) {
        String appId = appId(command);
        String notifyUrl = notBlank(command.notifyUrl()) ? command.notifyUrl() : cfg.getNotifyUrl();
        if (!notBlank(notifyUrl)) {
            throw new ChannelException(ChannelError.of(ApiCode.PARAM_INVALID, "NOTIFY_URL_MISSING", "未配置微信回调地址"));
        }
        try {
            return switch (command.scene()) {
                case APP -> appPrepay(command, appId, notifyUrl);
                case H5 -> h5Prepay(command, appId, notifyUrl);
                case JSAPI, MINI_PROGRAM -> jsapiPrepay(command, appId, notifyUrl);
                case NATIVE -> nativePrepay(command, appId, notifyUrl);
            };
        } catch (ChannelException e) {
            throw e;
        } catch (Exception e) {
            throw mapException(e, "下单");
        }
    }

    private PrepayResult appPrepay(PrepayCommand command, String appId, String notifyUrl) {
        com.wechat.pay.java.service.payments.app.model.PrepayRequest request =
                new com.wechat.pay.java.service.payments.app.model.PrepayRequest();
        request.setAppid(appId);
        request.setMchid(cfg.getMchId());
        request.setDescription(description(command));
        request.setOutTradeNo(command.outTradeNo());
        request.setNotifyUrl(notifyUrl);
        request.setTimeExpire(Times.iso(command.expireAt()));
        request.setAttach(command.attach());
        com.wechat.pay.java.service.payments.app.model.Amount amount =
                new com.wechat.pay.java.service.payments.app.model.Amount();
        amount.setTotal((int) command.amount());
        amount.setCurrency("CNY");
        request.setAmount(amount);

        PrepayWithRequestPaymentResponse response = appService.prepayWithRequestPayment(request);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("appId", response.getAppid());
        params.put("partnerId", response.getPartnerId());
        params.put("prepayId", response.getPrepayId());
        params.put("package", response.getPackageVal());
        params.put("nonceStr", response.getNonceStr());
        params.put("timeStamp", response.getTimestamp());
        params.put("sign", response.getSign());
        return new PrepayResult(NextAction.SDK, params, null, null);
    }

    private PrepayResult jsapiPrepay(PrepayCommand command, String appId, String notifyUrl) {
        com.wechat.pay.java.service.payments.jsapi.model.PrepayRequest request =
                new com.wechat.pay.java.service.payments.jsapi.model.PrepayRequest();
        request.setAppid(appId);
        request.setMchid(cfg.getMchId());
        request.setDescription(description(command));
        request.setOutTradeNo(command.outTradeNo());
        request.setNotifyUrl(notifyUrl);
        request.setTimeExpire(Times.iso(command.expireAt()));
        request.setAttach(command.attach());
        com.wechat.pay.java.service.payments.jsapi.model.Amount amount =
                new com.wechat.pay.java.service.payments.jsapi.model.Amount();
        amount.setTotal((int) command.amount());
        amount.setCurrency("CNY");
        request.setAmount(amount);
        com.wechat.pay.java.service.payments.jsapi.model.Payer payer =
                new com.wechat.pay.java.service.payments.jsapi.model.Payer();
        payer.setOpenid(command.openId());
        request.setPayer(payer);

        com.wechat.pay.java.service.payments.jsapi.model.PrepayWithRequestPaymentResponse response =
                jsapiService.prepayWithRequestPayment(request);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("appId", response.getAppId());
        params.put("timeStamp", response.getTimeStamp());
        params.put("nonceStr", response.getNonceStr());
        params.put("package", response.getPackageVal());
        params.put("signType", response.getSignType());
        params.put("paySign", response.getPaySign());
        return new PrepayResult(NextAction.SDK, params, null, null);
    }

    private PrepayResult h5Prepay(PrepayCommand command, String appId, String notifyUrl) {
        com.wechat.pay.java.service.payments.h5.model.PrepayRequest request =
                new com.wechat.pay.java.service.payments.h5.model.PrepayRequest();
        request.setAppid(appId);
        request.setMchid(cfg.getMchId());
        request.setDescription(description(command));
        request.setOutTradeNo(command.outTradeNo());
        request.setNotifyUrl(notifyUrl);
        request.setTimeExpire(Times.iso(command.expireAt()));
        request.setAttach(command.attach());
        com.wechat.pay.java.service.payments.h5.model.Amount amount =
                new com.wechat.pay.java.service.payments.h5.model.Amount();
        amount.setTotal((int) command.amount());
        amount.setCurrency("CNY");
        request.setAmount(amount);
        com.wechat.pay.java.service.payments.h5.model.SceneInfo sceneInfo =
                new com.wechat.pay.java.service.payments.h5.model.SceneInfo();
        sceneInfo.setPayerClientIp(command.clientIp());
        String appUrl = notBlank(command.returnUrl()) ? command.returnUrl() : cfg.getH5Domain();
        if (!notBlank(appUrl) || !(appUrl.startsWith("https://") || appUrl.startsWith("http://"))) {
            // 微信 H5 下单硬性要求 scene_info.h5_info.app_url 是已配置的站点域名，
            // 缺失时微信只回 PARAM_ERROR 的模糊报文，这里提前给可定位的错误。
            throw new ChannelException(ChannelError.of(ApiCode.PARAM_INVALID, "H5_APP_URL_MISSING",
                    "H5 支付必须提供 app_url：请设置 WECHAT_H5_DOMAIN（与商户平台 H5 支付授权域名一致）或传 returnUrl"));
        }
        com.wechat.pay.java.service.payments.h5.model.H5Info h5Info =
                new com.wechat.pay.java.service.payments.h5.model.H5Info();
        h5Info.setType("Wap");
        h5Info.setAppName(notBlank(command.subject()) ? command.subject() : "Rilapay");
        h5Info.setAppUrl(appUrl);
        sceneInfo.setH5Info(h5Info);
        request.setSceneInfo(sceneInfo);

        com.wechat.pay.java.service.payments.h5.model.PrepayResponse response = h5Service.prepay(request);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("h5Url", response.getH5Url());
        return new PrepayResult(NextAction.REDIRECT, params, null, null);
    }

    private PrepayResult nativePrepay(PrepayCommand command, String appId, String notifyUrl) {
        com.wechat.pay.java.service.payments.nativepay.model.PrepayRequest request =
                new com.wechat.pay.java.service.payments.nativepay.model.PrepayRequest();
        request.setAppid(appId);
        request.setMchid(cfg.getMchId());
        request.setDescription(description(command));
        request.setOutTradeNo(command.outTradeNo());
        request.setNotifyUrl(notifyUrl);
        request.setTimeExpire(Times.iso(command.expireAt()));
        request.setAttach(command.attach());
        com.wechat.pay.java.service.payments.nativepay.model.Amount amount =
                new com.wechat.pay.java.service.payments.nativepay.model.Amount();
        amount.setTotal((int) command.amount());
        amount.setCurrency("CNY");
        request.setAmount(amount);

        PrepayResponse response = nativePayService.prepay(request);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("codeUrl", response.getCodeUrl());
        return new PrepayResult(NextAction.QRCODE, params, null, null);
    }

    public QueryResult query(QueryCommand command) {
        try {
            com.wechat.pay.java.service.payments.app.model.QueryOrderByOutTradeNoRequest request =
                    new com.wechat.pay.java.service.payments.app.model.QueryOrderByOutTradeNoRequest();
            request.setMchid(cfg.getMchId());
            request.setOutTradeNo(command.outTradeNo());
            Transaction transaction = appService.queryOrderByOutTradeNo(request);
            return toQueryResult(transaction);
        } catch (Exception e) {
            throw mapException(e, "查单");
        }
    }

    private QueryResult toQueryResult(Transaction transaction) {
        String state = transaction.getTradeState() == null ? "UNKNOWN" : transaction.getTradeState().name();
        boolean paid = "SUCCESS".equals(state) || "REFUND".equals(state);
        boolean closed = "CLOSED".equals(state) || "REVOKED".equals(state);
        long paidAmount = paid && transaction.getAmount() != null && transaction.getAmount().getPayerTotal() != null
                ? transaction.getAmount().getPayerTotal() : 0L;
        Instant paidAt = paid && transaction.getSuccessTime() != null
                ? Times.parseIso(transaction.getSuccessTime()) : null;
        return new QueryResult(paid, closed, transaction.getTransactionId(), paidAmount, paidAt, state,
                Json.toJson(transaction));
    }

    public CloseResult close(QueryCommand command) {
        try {
            com.wechat.pay.java.service.payments.app.model.CloseOrderRequest request =
                    new com.wechat.pay.java.service.payments.app.model.CloseOrderRequest();
            request.setMchid(cfg.getMchId());
            request.setOutTradeNo(command.outTradeNo());
            appService.closeOrder(request);
            return new CloseResult(true, "CLOSED");
        } catch (Exception e) {
            ChannelException mapped = mapException(e, "关单");
            if ("ORDER_CLOSED".equals(mapped.error().rawCode()) || "ORDERPAID".equals(mapped.error().rawCode())) {
                throw mapped;
            }
            throw mapped;
        }
    }

    public RefundResult refund(RefundCommand command) {
        try {
            CreateRequest request = new CreateRequest();
            request.setOutTradeNo(command.outTradeNo());
            request.setOutRefundNo(command.outRefundNo());
            request.setReason(command.reason());
            request.setNotifyUrl(notBlank(command.notifyUrl()) ? command.notifyUrl() : cfg.getNotifyUrl());
            AmountReq amount = new AmountReq();
            amount.setRefund(command.refundAmount());
            amount.setTotal(command.totalAmount());
            amount.setCurrency("CNY");
            request.setAmount(amount);
            com.wechat.pay.java.service.refund.model.Refund refund = refundService.create(request);
            return new RefundResult(mapRefundStatus(refund.getStatus()), refund.getRefundId(),
                    refund.getSuccessTime() == null ? null : Times.parseIso(refund.getSuccessTime()),
                    refund.getStatus() == null ? null : refund.getStatus().name(), Json.toJson(refund));
        } catch (Exception e) {
            throw mapException(e, "退款");
        }
    }

    public RefundQueryResult queryRefund(RefundQueryCommand command) {
        try {
            QueryByOutRefundNoRequest request = new QueryByOutRefundNoRequest();
            request.setOutRefundNo(command.outRefundNo());
            com.wechat.pay.java.service.refund.model.Refund refund = refundService.queryByOutRefundNo(request);
            return new RefundQueryResult(mapRefundStatus(refund.getStatus()), refund.getRefundId(),
                    refund.getAmount() == null || refund.getAmount().getRefund() == null
                            ? 0L : refund.getAmount().getRefund(),
                    refund.getSuccessTime() == null ? null : Times.parseIso(refund.getSuccessTime()),
                    refund.getStatus() == null ? null : refund.getStatus().name());
        } catch (Exception e) {
            throw mapException(e, "退款查询");
        }
    }

    private RefundStatus mapRefundStatus(Status status) {
        if (status == null) {
            return RefundStatus.PROCESSING;
        }
        return switch (status) {
            case SUCCESS -> RefundStatus.SUCCESS;
            case CLOSED -> RefundStatus.CLOSED;
            case ABNORMAL -> RefundStatus.FAIL;
            default -> RefundStatus.PROCESSING;
        };
    }

    public NotifyResult parseNotify(Map<String, String> headers, String body, String contentType) {
        String eventType;
        try {
            JsonObject payload = Json.parseObject(body);
            eventType = payload.has("event_type") ? payload.get("event_type").getAsString() : "";
        } catch (Exception e) {
            throw new ChannelException(ChannelError.of(ApiCode.PARAM_INVALID, "BAD_BODY", "回调报文非法"));
        }
        RequestParam requestParam = new RequestParam.Builder()
                .serialNumber(headers.getOrDefault("Wechatpay-Serial", header(headers, "Wechatpay-Serial")))
                .signature(header(headers, "Wechatpay-Signature"))
                .nonce(header(headers, "Wechatpay-Nonce"))
                .timestamp(header(headers, "Wechatpay-Timestamp"))
                .signType(header(headers, "Wechatpay-Signature-Type"))
                .body(body)
                .build();
        try {
            if (eventType.startsWith("REFUND")) {
                com.wechat.pay.java.service.refund.model.Refund refund =
                        notificationParser.parse(requestParam, com.wechat.pay.java.service.refund.model.Refund.class);
                EventType mapped = "REFUND.SUCCESS".equals(eventType) ? EventType.REFUND_SUCCEEDED
                        : EventType.REFUND_FAILED;
                long refundAmount = refund.getAmount() == null || refund.getAmount().getRefund() == null
                        ? 0L : refund.getAmount().getRefund();
                long total = refund.getAmount() == null || refund.getAmount().getTotal() == null
                        ? 0L : refund.getAmount().getTotal();
                String refundJson = Json.toJson(refund);
                return new NotifyResult(Json.parseObject(body).get("id").getAsString(), eventType, mapped,
                        refund.getOutTradeNo(), refund.getOutRefundNo(), refund.getTransactionId(),
                        refund.getRefundId(), total, refundAmount,
                        refund.getSuccessTime() == null ? Instant.now() : Times.parseIso(refund.getSuccessTime()),
                        null, null, refund.getStatus() == null ? null : refund.getStatus().name(),
                        refundJson, currencyOf(refundJson));
            }
            Transaction transaction = notificationParser.parse(requestParam, Transaction.class);
            if (!"TRANSACTION.SUCCESS".equals(eventType)) {
                // 非支付成功事件（如 TRANSACTION.CLOSED / TRANSACTION.ABNORMAL）绝不能进支付成功分支，
                // 否则结果就是「钱没到，单变 PAID」。eventType 传 null 让上层按「忽略」处理。
                String transactionJson = Json.toJson(transaction);
                return new NotifyResult(Json.parseObject(body).get("id").getAsString(), eventType, null,
                        transaction.getOutTradeNo(), null, transaction.getTransactionId(), null,
                        transaction.getAmount() == null || transaction.getAmount().getTotal() == null
                                ? 0L : transaction.getAmount().getTotal(), 0L, Instant.now(),
                        transaction.getBankType(), null,
                        transaction.getTradeState() == null ? null : transaction.getTradeState().name(),
                        transactionJson, currencyOf(transactionJson));
            }
            if (transaction.getTradeState() != Transaction.TradeStateEnum.SUCCESS) {
                String transactionJson = Json.toJson(transaction);
                return new NotifyResult(Json.parseObject(body).get("id").getAsString(), eventType, null,
                        transaction.getOutTradeNo(), null, transaction.getTransactionId(), null,
                        transaction.getAmount() == null || transaction.getAmount().getTotal() == null
                                ? 0L : transaction.getAmount().getTotal(), 0L, Instant.now(),
                        transaction.getBankType(), null,
                        transaction.getTradeState() == null ? null : transaction.getTradeState().name(),
                        transactionJson, currencyOf(transactionJson));
            }
            if (notBlank(transaction.getMchid()) && !cfg.getMchId().equals(transaction.getMchid())) {
                throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "MCHID_MISMATCH",
                        "回调 mchid 与配置不一致"));
            }
            long total = transaction.getAmount() == null || transaction.getAmount().getTotal() == null
                    ? 0L : transaction.getAmount().getTotal();
            String openId = transaction.getPayer() == null ? null : transaction.getPayer().getOpenid();
            String transactionJson = Json.toJson(transaction);
            return new NotifyResult(Json.parseObject(body).get("id").getAsString(), eventType,
                    EventType.PAYMENT_SUCCEEDED, transaction.getOutTradeNo(), null, transaction.getTransactionId(),
                    null, total, 0L,
                    transaction.getSuccessTime() == null ? Instant.now() : Times.parseIso(transaction.getSuccessTime()),
                    transaction.getBankType(), openId,
                    transaction.getTradeState() == null ? null : transaction.getTradeState().name(),
                    transactionJson, currencyOf(transactionJson));
        } catch (ChannelException e) {
            throw e;
        } catch (Exception e) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "VERIFY_FAIL", e.getMessage()));
        }
    }

    /** 从渠道对象序列化结果中取币种（微信 amount.currency），缺省按 CNY 处理。 */
    private String currencyOf(String json) {
        try {
            JsonObject object = Json.parseObject(json);
            if (object.has("amount") && object.getAsJsonObject("amount").has("currency")
                    && !object.getAsJsonObject("amount").get("currency").isJsonNull()) {
                return object.getAsJsonObject("amount").get("currency").getAsString();
            }
        } catch (Exception ignored) {
            // 币种缺失不影响主流程，按 CNY 处理
        }
        return "CNY";
    }

    public BillResult downloadBill(BillCommand command) {
        try {
            GetTradeBillRequest request = new GetTradeBillRequest();
            request.setBillDate(command.billDate().toString());
            request.setBillType(BillType.ALL);
            QueryBillEntity bill = billDownloadService.getTradeBill(request);
            if (bill == null || bill.getDownloadUrl() == null) {
                throw new ChannelException(ChannelError.of(ApiCode.BILL_NOT_READY, "BILL_NOT_READY", "微信账单尚未生成"));
            }
            HttpResponse<byte[]> response = httpClient.send(
                    HttpRequest.newBuilder(URI.create(bill.getDownloadUrl())).timeout(Duration.ofSeconds(60)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            byte[] content = response.body();
            String fileName = "wechat-" + command.billDate() + ".csv";
            return new BillResult(command.billDate(), Channel.WECHAT, command.billType(), fileName, content,
                    Crypto.sha256Hex(content), "text/csv; charset=utf-8", bill.getDownloadUrl());
        } catch (ChannelException e) {
            throw e;
        } catch (Exception e) {
            throw mapException(e, "账单下载");
        }
    }

    @Override
    public Optional<String> defaultAppId(Scene scene) {
        return Optional.ofNullable(cfg.getAppIds().get(scene.name())).filter(this::notBlank);
    }

    @Override
    public String notifySuccessBody() {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", "SUCCESS");
        body.put("message", "成功");
        return Json.toJson(body);
    }

    @Override
    public String notifyFailBody(String message) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", "FAIL");
        body.put("message", message == null ? "" : message);
        return Json.toJson(body);
    }

    private ChannelException mapException(Exception e, String action) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (message.contains("timeout") || message.contains("Timeout") || message.contains("timed out")) {
            return new ChannelException(ChannelError.of(ApiCode.CHANNEL_TIMEOUT, "TIMEOUT", action + "超时: " + message));
        }
        if (message.contains("sign") || message.contains("Signature") || message.contains("certificate")) {
            return new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "SIGN_ERROR", action + "签名/证书异常: " + message));
        }
        String code = "UNKNOWN";
        JsonObject json = null;
        try {
            json = Json.parseObject(message);
            if (json.has("code")) {
                code = json.get("code").getAsString();
            }
        } catch (Exception ignored) {
            // 非 JSON 错误，保留 UNKNOWN
        }
        log.warn("微信{}失败 code={} message={}", action, code, message);
        if (json != null && json.has("message")) {
            return new ChannelException(ChannelError.of(ApiCode.CHANNEL_FAILED, code, json.get("message").getAsString()));
        }
        return new ChannelException(ChannelError.of(ApiCode.CHANNEL_FAILED, code, message));
    }

    private String description(PrepayCommand command) {
        String text = notBlank(command.subject()) ? command.subject() : command.outTradeNo();
        return text.length() > 127 ? text.substring(0, 127) : text;
    }

    private String header(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
