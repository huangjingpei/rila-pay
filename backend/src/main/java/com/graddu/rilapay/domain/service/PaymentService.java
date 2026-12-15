package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.channel.model.PrepayCommand;
import com.graddu.rilapay.channel.model.PrepayResult;
import com.graddu.rilapay.channel.model.QueryCommand;
import com.graddu.rilapay.channel.model.QueryResult;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Ids;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.enums.EventType;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.Scene;
import com.graddu.rilapay.domain.repository.PaymentOrderRepository;
import com.graddu.rilapay.domain.view.PayViews;
import com.graddu.rilapay.domain.view.Views;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 支付域服务：下单、查单、关单、强制同步与状态机（01 §1.5 / 02 §2.1~2.4）。
 */
@Slf4j
@Service
public class PaymentService {

    private static final Pattern TRADE_NO = Pattern.compile("^[A-Za-z0-9]{6,32}$");
    private static final Pattern SUBJECT_BAD = Pattern.compile("[<>'\"&]");
    private static final long MAX_AMOUNT = 100_000_000L;
    /** 下单串行化锁分片：同一订单号的并发请求互斥，避免各调一次渠道。 */
    private static final Object[] CREATE_LOCKS = new Object[256];

    static {
        for (int i = 0; i < CREATE_LOCKS.length; i++) {
            CREATE_LOCKS[i] = new Object();
        }
    }

    private final PaymentOrderRepository paymentRepository;
    private final ChannelRegistry channelRegistry;
    private final EventService eventService;
    private final AlertService alertService;
    private final OrderAccessGuard accessGuard;
    private final RilapayProperties properties;
    /** 关单前查单发现已支付时，纠正状态必须在**独立事务**里提交（否则会被 ORDER_PAID 异常回滚）。 */
    private final TransactionTemplate requiresNew;

    public PaymentService(PaymentOrderRepository paymentRepository, ChannelRegistry channelRegistry,
                          EventService eventService, AlertService alertService, OrderAccessGuard accessGuard,
                          RilapayProperties properties,
                          org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.paymentRepository = paymentRepository;
        this.channelRegistry = channelRegistry;
        this.eventService = eventService;
        this.alertService = alertService;
        this.accessGuard = accessGuard;
        this.properties = properties;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ 下单
    /**
     * 下单幂等靠唯一键而不是「先查后插」：并发同号请求只有一笔能落库，其余回读既有订单返回首次结果
     * （01 §2.8 第 1 行）。同一订单号的请求在进程内串行，避免各自调一次渠道产生两笔预支付单。
     */
    public Views.PaymentView create(Dtos.CreatePaymentRequest request, String userAgent) {
        validate(request);

        Instant now = Instant.now();
        Instant expireAt = request.expireAt() == null ? now.plus(Duration.ofMinutes(15))
                : Times.parseIso(request.expireAt());
        if (request.expireAt() != null) {
            if (expireAt.isBefore(now.plus(Duration.ofMinutes(5))) || expireAt.isAfter(now.plus(Duration.ofHours(2)))) {
                throw new ApiException(ApiCode.PARAM_INVALID, "expireAt 必须介于 5 分钟到 2 小时之间");
            }
        }

        if (request.channel() == com.graddu.rilapay.domain.enums.Channel.WECHAT
                && request.scene() == Scene.H5 && userAgent != null
                && userAgent.toLowerCase().contains("micromessenger")) {
            throw new ApiException(ApiCode.SCENE_MISMATCH, "微信内置浏览器不支持 H5 支付，请改用 JSAPI 场景");
        }

        synchronized (lockOf(request.outTradeNo())) {
            PaymentOrder order = paymentRepository.findByOutTradeNo(request.outTradeNo()).orElse(null);
            if (order == null) {
                order = insertOrder(request, expireAt, now);
            }
            Views.PaymentView view = resumeOrPrepay(order, request, now);
            Metrics.inc(Metrics.PAYMENT_CREATED);
            riskScan(request, order);
            return view;
        }
    }

    /**
     * 资金风险告警（不拦截）：单笔大额、同一 IP 短时多笔。阈值见 {@code rilapay.limit.*}。
     */
    private void riskScan(Dtos.CreatePaymentRequest request, PaymentOrder order) {
        RilapayProperties.Limit limit = properties.getLimit();
        if (request.amount() != null && request.amount() >= limit.getLargeAmountThreshold()) {
            alertService.alert("LARGE_AMOUNT_ORDER", AlertService.WARN, request.outTradeNo(),
                    "单笔大额下单 amount=" + request.amount() + " 分",
                    AlertService.detail("amount", request.amount(), "channel", request.channel(),
                            "clientIp", request.clientIp(), "appId", request.appId()));
        }
        if (request.clientIp() != null && !request.clientIp().isBlank()) {
            Instant since = Instant.now().minusSeconds(limit.getBurstWindowSeconds());
            long count = paymentRepository.countByClientIpAndCreatedAtAfter(request.clientIp(), since);
            if (count >= limit.getBurstOrderCount()) {
                alertService.alert("ORDER_BURST", AlertService.WARN, request.outTradeNo(),
                        "同一 IP 短时大量下单 count=" + count + " window=" + limit.getBurstWindowSeconds() + "s",
                        AlertService.detail("clientIp", request.clientIp(), "count", count,
                                "threshold", limit.getBurstOrderCount()));
            }
        }
    }

    /** 插入新订单；并发撞唯一键时回读并返回既有订单，不向调用方抛 5xx。 */
    private PaymentOrder insertOrder(Dtos.CreatePaymentRequest request, Instant expireAt, Instant now) {
        PaymentOrder order = new PaymentOrder();
        order.setOutTradeNo(request.outTradeNo());
        order.setChannel(request.channel());
        order.setScene(request.scene());
        order.setStatus(PaymentStatus.INIT);
        order.setAmount(request.amount());
        order.setPaidAmount(0L);
        order.setRefundedAmount(0L);
        order.setCurrency("CNY");
        order.setSubject(request.subject());
        order.setDescription(request.description());
        order.setAttach(request.attach());
        order.setAppId(request.appId());
        order.setOpenId(request.openId());
        order.setClientIp(request.clientIp());
        order.setReturnUrl(request.returnUrl());
        order.setExpireAt(expireAt);
        order.setCreatedAt(now);
        order.setChannelMode(channelRegistry.modeOf(request.channel()));
        try {
            return paymentRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            log.info("下单并发撞唯一键，回读既有订单 outTradeNo={}", request.outTradeNo());
            return paymentRepository.findByOutTradeNo(request.outTradeNo())
                    .orElseThrow(() -> new ApiException(ApiCode.SYSTEM_ERROR, "订单号冲突且回读失败，请重试"));
        }
    }

    /** 既有订单的一致性校验与幂等返回；需要时才发起预支付。 */
    private Views.PaymentView resumeOrPrepay(PaymentOrder order, Dtos.CreatePaymentRequest request, Instant now) {
        if (order.getChannel() != request.channel() || order.getScene() != request.scene()
                || order.getAmount() != request.amount()) {
            alertService.alert("ORDER_ATTRIBUTE_CONFLICT", AlertService.ERROR, order.getOutTradeNo(),
                    "同订单号下单参数不一致（渠道/场景/金额）",
                    AlertService.detail("storedChannel", order.getChannel(), "requestChannel", request.channel(),
                            "storedScene", order.getScene(), "requestScene", request.scene(),
                            "storedAmount", order.getAmount(), "requestAmount", request.amount()));
            throw new ApiException(ApiCode.TRADE_NO_INVALID, "订单号已被其他订单占用（渠道/场景/金额不一致）");
        }
        String storedCurrency = order.getCurrency() == null ? "CNY" : order.getCurrency();
        if (!storedCurrency.equalsIgnoreCase(request.currency())) {
            alertService.alert("CURRENCY_MISMATCH", AlertService.ERROR, order.getOutTradeNo(),
                    "同订单号下单币种不一致",
                    AlertService.detail("storedCurrency", storedCurrency, "requestCurrency", request.currency()));
            throw new ApiException(ApiCode.PARAM_INVALID, "订单号已被其他订单占用（币种不一致）");
        }
        switch (order.getStatus()) {
            case PAID, REFUNDING -> throw new ApiException(ApiCode.ORDER_PAID, "订单已支付，请勿重复下单");
            case CLOSED -> throw new ApiException(ApiCode.ORDER_CLOSED, "订单已关闭，请重新下单");
            case REFUNDED -> throw new ApiException(ApiCode.STATUS_NOT_ALLOWED, "订单当前状态不允许下单");
            default -> {
            }
        }
        if (order.getExpireAt() != null && order.getExpireAt().isBefore(now)) {
            throw new ApiException(ApiCode.ORDER_EXPIRED, "订单已过期，请重新下单");
        }
        if (order.getChannelParamsJson() != null && order.getNextAction() != null) {
            // 幂等：复用首次结果，不重复创建渠道订单
            return PayViews.of(order);
        }

        PaymentChannelAdapter adapter = channelRegistry.adapter(request.channel());
        String appId = request.appId();
        if (appId == null || appId.isBlank()) {
            appId = adapter.defaultAppId(request.scene()).orElse(null);
        }
        PrepayCommand command = new PrepayCommand(order.getOutTradeNo(), order.getScene(), order.getAmount(),
                order.getCurrency(), order.getSubject(), order.getDescription(), order.getExpireAt(),
                order.getClientIp(), order.getOpenId(), appId, order.getAttach(), order.getReturnUrl(), null);
        try {
            PrepayResult result = adapter.prepay(command);
            order.setAppId(appId);
            order.setNextAction(result.nextAction());
            order.setChannelParamsJson(Json.toJson(result.channelParams()));
            order.setPrepayCreatedAt(Instant.now());
            order.setChannelMode(adapter.mode());
            order.setStatus(PaymentStatus.PAYING);
            paymentRepository.save(order);
            log.info("下单成功 outTradeNo={} channel={} scene={} mode={} nextAction={}", order.getOutTradeNo(),
                    order.getChannel(), order.getScene(), adapter.mode(), result.nextAction());
            return PayViews.of(order);
        } catch (ChannelException e) {
            log.warn("下单失败 outTradeNo={} channel={} code={} msg={}", order.getOutTradeNo(),
                    order.getChannel(), e.error().rawCode(), e.error().rawMessage());
            throw e.toApiException();
        }
    }

    private Object lockOf(String outTradeNo) {
        return CREATE_LOCKS[(outTradeNo.hashCode() & 0x7fffffff) % CREATE_LOCKS.length];
    }

    private void validate(Dtos.CreatePaymentRequest request) {
        if (request == null) {
            throw new ApiException(ApiCode.PARAM_INVALID, "请求体为空");
        }
        if (request.outTradeNo() == null || !TRADE_NO.matcher(request.outTradeNo()).matches()) {
            throw new ApiException(ApiCode.TRADE_NO_INVALID, "outTradeNo 必须为 6~32 位字母数字");
        }
        if (request.channel() == null || request.scene() == null) {
            throw new ApiException(ApiCode.PARAM_INVALID, "channel / scene 必填");
        }
        if (request.amount() == null || request.amount() <= 0 || request.amount() > MAX_AMOUNT) {
            throw new ApiException(ApiCode.AMOUNT_INVALID, "amount 必须为 1~100000000 分");
        }
        if (request.currency() == null || !"CNY".equals(request.currency())) {
            throw new ApiException(ApiCode.PARAM_INVALID, "currency 目前仅支持 CNY");
        }
        if (request.subject() == null || request.subject().isBlank() || request.subject().length() > 127
                || SUBJECT_BAD.matcher(request.subject()).find()) {
            throw new ApiException(ApiCode.PARAM_INVALID, "subject 必填、≤127 且不能包含 <>'\"&");
        }
        if (request.scene() == Scene.H5 && (request.clientIp() == null || request.clientIp().isBlank())) {
            throw new ApiException(ApiCode.PARAM_INVALID, "H5 场景必须传 clientIp（渠道下单必需）");
        }
        if ((request.scene() == Scene.JSAPI || request.scene() == Scene.MINI_PROGRAM)
                && (request.openId() == null || request.openId().isBlank())) {
            throw new ApiException(ApiCode.OPEN_ID_INVALID, "JSAPI/小程序场景必须传 openId");
        }
    }

    // ------------------------------------------------------------------ 查单
    @Transactional
    public Dtos.QueryPaymentData query(String outTradeNo, boolean refresh, String callerAppId) {
        PaymentOrder order = requireOrder(outTradeNo);
        accessGuard.verify(order, callerAppId, "payment.query");
        boolean stale = true;
        if (refresh && !order.getStatus().isTerminal()) {
            try {
                QueryResult result = channelRegistry.adapter(order.getChannel())
                        .query(new QueryCommand(outTradeNo, order.getChannelTradeNo()));
                applyQueryResult(order, result);
                stale = false;
            } catch (ChannelException e) {
                log.warn("查单失败，返回本地状态 outTradeNo={} code={}", outTradeNo, e.error().rawCode());
                stale = true;
            }
            order = requireOrder(outTradeNo);
        }
        return new Dtos.QueryPaymentData(stale, Times.iso(Instant.now()), PayViews.of(order));
    }

    // ------------------------------------------------------------------ 关单
    @Transactional
    public Dtos.ClosePaymentData close(String outTradeNo, String reason, String callerAppId) {
        PaymentOrder order = requireOrder(outTradeNo);
        accessGuard.verify(order, callerAppId, "payment.close");
        if (order.getStatus() == PaymentStatus.CLOSED) {
            return new Dtos.ClosePaymentData(false, PayViews.of(order));
        }
        if (EnumSet.of(PaymentStatus.PAID, PaymentStatus.REFUNDING, PaymentStatus.REFUNDED)
                .contains(order.getStatus())) {
            throw new ApiException(ApiCode.STATUS_NOT_ALLOWED, "订单已支付或已退款，不允许关单");
        }
        // 关单前必须先向渠道确认状态：已支付的订单一旦在本地关掉，就会变成「钱收了、单关了」的资金敞口。
        boolean channelOrderExists = order.getPrepayCreatedAt() != null || order.getNextAction() != null;
        if (channelOrderExists) {
            QueryResult confirmed;
            try {
                confirmed = channelRegistry.adapter(order.getChannel())
                        .query(new QueryCommand(outTradeNo, order.getChannelTradeNo()));
            } catch (ChannelException e) {
                // 查不到 = 无法确认「未支付」，此时关单风险高于不关单，拒绝并让调用方重试
                alertService.alert("CLOSE_CONFIRM_FAILED", AlertService.WARN, outTradeNo,
                        "关单前查单失败，已拒绝关单",
                        AlertService.detail("channel", order.getChannel(), "channelCode", e.error().rawCode(),
                                "channelMessage", e.error().rawMessage()));
                throw e.toApiException();
            }
            if (confirmed.paid()) {
                // 纠正必须独立提交：外层事务马上会因为 ORDER_PAID 回滚
                requiresNew.executeWithoutResult(status -> {
                    PaymentOrder fresh = paymentRepository.findByOutTradeNo(outTradeNo).orElse(null);
                    if (fresh != null) {
                        applyQueryResult(fresh, confirmed);
                    }
                });
                alertService.alert("CLOSE_BLOCKED_PAID", AlertService.ERROR, outTradeNo,
                        "关单前查单发现渠道已支付，已拒绝关单并纠正本地状态");
                throw new ApiException(ApiCode.ORDER_PAID, "渠道显示订单已支付，禁止关单");
            }
            if (!confirmed.closed()) {
                try {
                    channelRegistry.adapter(order.getChannel())
                            .close(new QueryCommand(outTradeNo, order.getChannelTradeNo()));
                } catch (ChannelException e) {
                    throw e.toApiException();
                }
            }
        }
        int updated = paymentRepository.casClosed(outTradeNo,
                EnumSet.of(PaymentStatus.INIT, PaymentStatus.PAYING), PaymentStatus.CLOSED,
                Instant.now(), reason == null ? "USER_CANCEL" : reason);
        if (updated > 0) {
            PaymentOrder latest = requireOrder(outTradeNo);
            Metrics.inc(Metrics.PAYMENT_CLOSED);
            eventService.publish(EventType.PAYMENT_CLOSED, latest, null,
                    Map.of("closeReason", reason == null ? "USER_CANCEL" : reason));
            log.info("关单成功 outTradeNo={} reason={}", outTradeNo, reason);
            return new Dtos.ClosePaymentData(true, PayViews.of(latest));
        }
        return new Dtos.ClosePaymentData(false, PayViews.of(requireOrder(outTradeNo)));
    }

    // -------------------------------------------------------------- 强制同步
    @Transactional
    public Dtos.SyncPaymentData sync(String outTradeNo, String callerAppId) {
        PaymentOrder order = requireOrder(outTradeNo);
        accessGuard.verify(order, callerAppId, "payment.sync");
        String previous = order.getStatus().name();
        QueryResult result;
        try {
            result = channelRegistry.adapter(order.getChannel())
                    .query(new QueryCommand(outTradeNo, order.getChannelTradeNo()));
        } catch (ChannelException e) {
            throw e.toApiException();
        }
        boolean changed = applyQueryResult(order, result);
        PaymentOrder latest = requireOrder(outTradeNo);
        return new Dtos.SyncPaymentData(PayViews.of(latest), changed, previous, "CHANNEL_QUERY");
    }

    /**
     * 以渠道查询结果为准迁移状态，返回是否发生变化。
     */
    @Transactional
    public boolean applyQueryResult(PaymentOrder order, QueryResult result) {
        Instant now = Instant.now();
        if (result.paid()) {
            if (order.getStatus() == PaymentStatus.CLOSED) {
                alertService.alert("PAID_AFTER_CLOSED", AlertService.CRITICAL, order.getOutTradeNo(),
                        "订单已关闭但渠道显示支付成功，需人工退款",
                        AlertService.detail("channelStatus", result.rawStatus() == null ? "" : result.rawStatus(),
                                "channelTradeNo", result.channelTradeNo()));
                eventService.publishIndependent(EventType.PAYMENT_ABNORMAL, order, null,
                        Map.of("abnormalType", "PAID_AFTER_CLOSED",
                                "channelStatus", result.rawStatus() == null ? "" : result.rawStatus()));
                log.error("异常：订单已关闭但渠道显示支付成功 outTradeNo={}", order.getOutTradeNo());
                return false;
            }
            if (order.getStatus() == PaymentStatus.PAID || order.getStatus() == PaymentStatus.REFUNDING
                    || order.getStatus() == PaymentStatus.REFUNDED) {
                return false;
            }
            long paidAmount = result.paidAmount() > 0 ? result.paidAmount() : order.getAmount();
            // 查单也是一条「渠道 → 本地」的资金入口，金额不一致必须拒绝落 PAID
            if (paidAmount != order.getAmount()) {
                alertService.alert("AMOUNT_MISMATCH", AlertService.CRITICAL, order.getOutTradeNo(),
                        "查单金额与订单不符，已拒绝置为已支付",
                        AlertService.detail("expectedAmount", order.getAmount(), "channelAmount", paidAmount,
                                "source", "CHANNEL_QUERY"));
                eventService.publishIndependent(EventType.PAYMENT_ABNORMAL, order, null, Map.of(
                        "abnormalType", "AMOUNT_MISMATCH",
                        "expectedAmount", order.getAmount(),
                        "channelAmount", paidAmount));
                return false;
            }
            int updated = paymentRepository.casPaid(order.getOutTradeNo(),
                    EnumSet.of(PaymentStatus.INIT, PaymentStatus.PAYING), PaymentStatus.PAID,
                    result.paidAt() == null ? now : result.paidAt(), paidAmount, result.channelTradeNo());
            if (updated > 0) {
                Metrics.inc(Metrics.PAYMENT_SUCCEEDED);
                PaymentOrder latest = requireOrder(order.getOutTradeNo());
                eventService.publish(EventType.PAYMENT_SUCCEEDED, latest, null,
                        Map.of("payMethod", "UNKNOWN", "syncSource", "CHANNEL_QUERY"));
                return true;
            }
            return false;
        }
        if (result.closed() && (order.getStatus() == PaymentStatus.INIT || order.getStatus() == PaymentStatus.PAYING)) {
            int updated = paymentRepository.casClosed(order.getOutTradeNo(),
                    EnumSet.of(PaymentStatus.INIT, PaymentStatus.PAYING), PaymentStatus.CLOSED, now,
                    "CHANNEL_CLOSED");
            if (updated > 0) {
                PaymentOrder latest = requireOrder(order.getOutTradeNo());
                eventService.publish(EventType.PAYMENT_CLOSED, latest, null, Map.of("closeReason", "CHANNEL_CLOSED"));
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------- 回调驱动的状态迁移
    @Transactional
    public void applyPaymentNotify(String outTradeNo, long amount, String currency, String channelTradeNo,
                                   Instant paidAt, String payMethod, String payerOpenId) {
        PaymentOrder order = paymentRepository.findByOutTradeNo(outTradeNo).orElse(null);
        if (order == null) {
            throw new ApiException(ApiCode.ORDER_NOT_FOUND, "回调订单不存在: " + outTradeNo);
        }
        String expectedCurrency = order.getCurrency() == null ? "CNY" : order.getCurrency();
        String actualCurrency = currency == null || currency.isBlank() ? "CNY"
                : currency.trim().toUpperCase(java.util.Locale.ROOT);
        if (!expectedCurrency.equalsIgnoreCase(actualCurrency)) {
            alertService.alert("CURRENCY_MISMATCH", AlertService.CRITICAL, outTradeNo,
                    "回调币种与订单币种不符，已拒绝处理",
                    AlertService.detail("expectedCurrency", expectedCurrency, "channelCurrency", actualCurrency,
                            "channelTradeNo", channelTradeNo));
            eventService.publishIndependent(EventType.PAYMENT_ABNORMAL, order, null, Map.of(
                    "abnormalType", "CURRENCY_MISMATCH",
                    "expectedCurrency", expectedCurrency,
                    "channelCurrency", actualCurrency));
            throw new ApiException(ApiCode.AMOUNT_MISMATCH,
                    "回调币种与订单不符: local=" + expectedCurrency + " channel=" + actualCurrency);
        }
        if (order.getAmount() != amount) {
            alertService.alert("AMOUNT_MISMATCH", AlertService.CRITICAL, outTradeNo,
                    "回调金额与订单金额不符，已拒绝处理",
                    AlertService.detail("expectedAmount", order.getAmount(), "channelAmount", amount,
                            "channelTradeNo", channelTradeNo));
            eventService.publishIndependent(EventType.PAYMENT_ABNORMAL, order, null, Map.of(
                    "abnormalType", "AMOUNT_MISMATCH",
                    "expectedAmount", order.getAmount(),
                    "channelAmount", amount));
            throw new ApiException(ApiCode.AMOUNT_MISMATCH,
                    "回调金额与订单不符: local=" + order.getAmount() + " channel=" + amount);
        }
        if (order.getStatus() == PaymentStatus.CLOSED) {
            alertService.alert("PAID_AFTER_CLOSED", AlertService.CRITICAL, outTradeNo,
                    "关单后收到支付成功回调，需人工退款",
                    AlertService.detail("channelTradeNo", channelTradeNo == null ? "" : channelTradeNo));
            eventService.publishIndependent(EventType.PAYMENT_ABNORMAL, order, null, Map.of(
                    "abnormalType", "PAID_AFTER_CLOSED",
                    "channelTradeNo", channelTradeNo == null ? "" : channelTradeNo));
            log.error("异常：关单后收到支付成功回调 outTradeNo={}", outTradeNo);
            return;
        }
        if (order.getStatus() == PaymentStatus.PAID || order.getStatus() == PaymentStatus.REFUNDING
                || order.getStatus() == PaymentStatus.REFUNDED) {
            log.info("重复成功回调，忽略 outTradeNo={}", outTradeNo);
            return;
        }
        int updated = paymentRepository.casPaid(outTradeNo,
                EnumSet.of(PaymentStatus.INIT, PaymentStatus.PAYING), PaymentStatus.PAID,
                paidAt == null ? Instant.now() : paidAt, amount, channelTradeNo);
        if (updated == 0) {
            log.info("回调并发已被处理，忽略 outTradeNo={}", outTradeNo);
            return;
        }
        Metrics.inc(Metrics.PAYMENT_SUCCEEDED);
        PaymentOrder latest = requireOrder(outTradeNo);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("payMethod", payMethod == null ? "UNKNOWN" : payMethod);
        if (payerOpenId != null) {
            extra.put("payerOpenIdMasked", mask(payerOpenId));
        }
        eventService.publish(EventType.PAYMENT_SUCCEEDED, latest, null, extra);
        log.info("支付成功 outTradeNo={} channelTradeNo={} amount={}", outTradeNo, channelTradeNo, amount);
    }

    private String mask(String openId) {
        if (openId.length() <= 8) {
            return "***";
        }
        return openId.substring(0, 4) + "***" + openId.substring(openId.length() - 4);
    }

    public PaymentOrder requireOrder(String outTradeNo) {
        return paymentRepository.findByOutTradeNo(outTradeNo)
                .orElseThrow(() -> new ApiException(ApiCode.ORDER_NOT_FOUND, "订单不存在: " + outTradeNo));
    }

    public List<PaymentOrder> recent() {
        return paymentRepository.findTop50ByOrderByCreatedAtDesc();
    }

    public List<PaymentOrder> pendingForCompensation(int timeoutSeconds) {
        Instant before = Instant.now().minusSeconds(timeoutSeconds);
        return paymentRepository.findTop100ByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
                PaymentStatus.PAYING, before);
    }

    public List<PaymentOrder> expiredUnpaid() {
        return paymentRepository.findTop100ByStatusInAndExpireAtBeforeOrderByExpireAtAsc(
                EnumSet.of(PaymentStatus.INIT, PaymentStatus.PAYING), Instant.now());
    }

    public String newRequestId() {
        return Ids.requestId();
    }
}
