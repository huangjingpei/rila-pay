package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.channel.model.NotifyResult;
import com.graddu.rilapay.channel.model.RefundCommand;
import com.graddu.rilapay.channel.model.RefundQueryCommand;
import com.graddu.rilapay.channel.model.RefundQueryResult;
import com.graddu.rilapay.channel.model.RefundResult;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.entity.RefundOrder;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.repository.PaymentOrderRepository;
import com.graddu.rilapay.domain.repository.RefundOrderRepository;
import com.graddu.rilapay.domain.view.PayViews;
import com.graddu.rilapay.domain.view.Views;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 退款域服务（02 §2.5~2.7）：退款单号唯一、同号重试、累计退款校验、退款状态机。
 */
@Slf4j
@Service
public class RefundService {

    private static final Pattern TRADE_NO = Pattern.compile("^[A-Za-z0-9]{6,32}$");
    private static final int MAX_RETRY_PER_DAY = 3;

    private final RefundOrderRepository refundRepository;
    private final PaymentOrderRepository paymentRepository;
    private final ChannelRegistry channelRegistry;
    private final PaymentService paymentService;
    private final EventService eventService;
    private final AlertService alertService;
    private final OrderAccessGuard accessGuard;

    public RefundService(RefundOrderRepository refundRepository, PaymentOrderRepository paymentRepository,
                         ChannelRegistry channelRegistry, PaymentService paymentService,
                         EventService eventService, AlertService alertService, OrderAccessGuard accessGuard) {
        this.refundRepository = refundRepository;
        this.paymentRepository = paymentRepository;
        this.channelRegistry = channelRegistry;
        this.paymentService = paymentService;
        this.eventService = eventService;
        this.alertService = alertService;
        this.accessGuard = accessGuard;
    }

    /**
     * 退款创建：先落退款单并提交，再调渠道——退款回调可能比渠道响应更早到达，行必须先可见。
     * 累计额度用支付单行的 CAS 预占（{@code refundedAmount + 本次 <= paidAmount}），杜绝并发超退。
     */
    public Dtos.RefundData create(Dtos.CreateRefundRequest request, String callerAppId) {
        if (request.outRefundNo() == null || !TRADE_NO.matcher(request.outRefundNo()).matches()) {
            throw new ApiException(ApiCode.TRADE_NO_INVALID, "outRefundNo 必须为 6~32 位字母数字");
        }
        if (request.outTradeNo() == null || !TRADE_NO.matcher(request.outTradeNo()).matches()) {
            throw new ApiException(ApiCode.TRADE_NO_INVALID, "outTradeNo 必须为 6~32 位字母数字");
        }
        if (request.refundAmount() == null || request.refundAmount() <= 0) {
            throw new ApiException(ApiCode.AMOUNT_INVALID, "refundAmount 必须大于 0");
        }
        PaymentOrder order = paymentService.requireOrder(request.outTradeNo());
        accessGuard.verify(order, callerAppId, "refund.create");
        if (order.getStatus() == PaymentStatus.CLOSED) {
            throw new ApiException(ApiCode.STATUS_NOT_ALLOWED, "订单未支付或已关闭，不允许退款");
        }
        if (order.getStatus() == PaymentStatus.REFUNDED) {
            throw new ApiException(ApiCode.STATUS_NOT_ALLOWED, "订单已全额退款");
        }
        if (order.getStatus() == PaymentStatus.INIT || order.getStatus() == PaymentStatus.PAYING) {
            throw new ApiException(ApiCode.STATUS_NOT_ALLOWED, "订单尚未支付，不允许退款");
        }
        if (request.totalAmount() != null && request.totalAmount() != order.getPaidAmount()) {
            alertService.alert("AMOUNT_MISMATCH", AlertService.CRITICAL, request.outTradeNo(),
                    "退款请求 totalAmount 与实收不符，已拒绝",
                    AlertService.detail("paidAmount", order.getPaidAmount(),
                            "requestTotalAmount", request.totalAmount(),
                            "outRefundNo", request.outRefundNo()));
            throw new ApiException(ApiCode.AMOUNT_MISMATCH,
                    "totalAmount 与实收不一致: paid=" + order.getPaidAmount() + " 传入=" + request.totalAmount());
        }
        String currency = order.getCurrency() == null ? "CNY" : order.getCurrency();
        if (!"CNY".equalsIgnoreCase(currency)) {
            alertService.alert("CURRENCY_MISMATCH", AlertService.CRITICAL, request.outTradeNo(),
                    "订单币种非 CNY，退款已拒绝", AlertService.detail("currency", currency));
            throw new ApiException(ApiCode.PARAM_INVALID, "订单币种 " + currency + " 暂不支持退款");
        }
        if (request.refundAmount() > order.getPaidAmount()) {
            alertService.alert("REFUND_EXCEED", AlertService.ERROR, request.outTradeNo(),
                    "单笔退款金额超过实收，已拒绝",
                    AlertService.detail("refundAmount", request.refundAmount(),
                            "paidAmount", order.getPaidAmount(), "outRefundNo", request.outRefundNo()));
            throw new ApiException(ApiCode.REFUND_EXCEED,
                    "单笔退款金额超过实收: 本次=" + request.refundAmount() + " 实收=" + order.getPaidAmount());
        }

        Optional<RefundOrder> exists = refundRepository.findByOutRefundNo(request.outRefundNo());
        if (exists.isPresent()) {
            RefundOrder refund = exists.get();
            if (!refund.getOutTradeNo().equals(request.outTradeNo())
                    || refund.getRefundAmount() != request.refundAmount()) {
                throw new ApiException(ApiCode.TRADE_NO_INVALID, "退款单号已被其他退款占用");
            }
            log.info("退款幂等返回 outRefundNo={}", request.outRefundNo());
            return new Dtos.RefundData(PayViews.of(refund, order));
        }

        long inFlight = refundRepository.sumRefundAmount(order.getOutTradeNo(),
                EnumSet.of(RefundStatus.APPLIED, RefundStatus.PROCESSING, RefundStatus.SUCCESS));
        if (inFlight + request.refundAmount() > order.getPaidAmount()) {
            throw new ApiException(ApiCode.REFUND_EXCEED,
                    "累计退款超过实收: 已申请=" + inFlight + " 本次=" + request.refundAmount()
                            + " 实收=" + order.getPaidAmount());
        }
        // 并发防线：以支付单行的条件更新预占额度，只有「已占 + 本次 ≤ 实收」才成功；
        // 上面那次汇总校验只用于给出可读的错误信息，真正防超退靠这里的 CAS。
        int reserved = paymentRepository.reserveRefundAmount(order.getOutTradeNo(), request.refundAmount());
        if (reserved == 0) {
            throw new ApiException(ApiCode.REFUND_EXCEED,
                    "累计退款超过实收（并发预占失败）: 本次=" + request.refundAmount()
                            + " 实收=" + order.getPaidAmount());
        }

        RefundOrder refund = new RefundOrder();
        refund.setOutRefundNo(request.outRefundNo());
        refund.setOutTradeNo(request.outTradeNo());
        refund.setChannel(order.getChannel());
        refund.setStatus(RefundStatus.APPLIED);
        refund.setRefundAmount(request.refundAmount());
        refund.setTotalAmount(order.getPaidAmount());
        refund.setReason(request.reason());
        refund.setAttach(request.attach());
        refund.setCreatedAt(Instant.now());
        refund.setAttemptCount(1);
        refund.setLastAttemptAt(Instant.now());
        try {
            refund = refundRepository.save(refund);
            Metrics.inc(Metrics.REFUND_CREATED);
        } catch (DataIntegrityViolationException e) {
            // 并发同号：回读既有退款单并释放本次预占
            recalculateOrder(order.getOutTradeNo());
            RefundOrder concurrent = requireRefund(request.outRefundNo());
            return new Dtos.RefundData(PayViews.of(concurrent,
                    paymentService.requireOrder(concurrent.getOutTradeNo())));
        }

        PaymentChannelAdapter adapter = channelRegistry.adapter(order.getChannel());
        try {
            RefundResult result = adapter.refund(new RefundCommand(refund.getOutRefundNo(), order.getOutTradeNo(),
                    order.getChannelTradeNo(), refund.getRefundAmount(), order.getPaidAmount(),
                    refund.getReason(), null));
            switch (result.status()) {
                case SUCCESS -> {
                    refundRepository.finish(refund.getOutRefundNo(), RefundStatus.SUCCESS,
                            result.channelRefundNo(), result.refundedAt() == null ? Instant.now() : result.refundedAt());
                    recalculateOrder(order.getOutTradeNo());
                    publishRefund(RefundEvent.SUCCEEDED, refund.getOutRefundNo());
                }
                case FAIL, CLOSED -> {
                    refundRepository.fail(refund.getOutRefundNo(), result.status(),
                            ApiCode.CHANNEL_FAILED.code(), result.channelRefundNo());
                    recalculateOrder(order.getOutTradeNo());
                    publishRefund(RefundEvent.FAILED, refund.getOutRefundNo());
                }
                default -> {
                    // 回调可能已经先一步把状态改成 SUCCESS/FAIL，这里只在仍为 APPLIED 时迁移
                    refundRepository.casStatus(refund.getOutRefundNo(), EnumSet.of(RefundStatus.APPLIED),
                            RefundStatus.PROCESSING, result.channelRefundNo());
                    recalculateOrder(order.getOutTradeNo());
                }
            }
        } catch (ChannelException e) {
            refundRepository.fail(refund.getOutRefundNo(), RefundStatus.FAIL, e.error().code().code(),
                    null);
            recalculateOrder(order.getOutTradeNo());
            publishRefund(RefundEvent.FAILED, refund.getOutRefundNo());
            throw e.toApiException();
        }

        RefundOrder latest = requireRefund(refund.getOutRefundNo());
        PaymentOrder latestOrder = paymentService.requireOrder(latest.getOutTradeNo());
        return new Dtos.RefundData(PayViews.of(latest, latestOrder));
    }

    @Transactional
    public Dtos.RefundQueryData query(String outRefundNo, boolean refresh, String callerAppId) {
        RefundOrder refund = requireRefund(outRefundNo);
        accessGuard.verify(paymentService.requireOrder(refund.getOutTradeNo()), callerAppId, "refund.query");
        boolean stale = true;
        if (refresh && !refund.getStatus().isFinal()) {
            try {
                RefundQueryResult result = channelRegistry.adapter(refund.getChannel())
                        .queryRefund(new RefundQueryCommand(outRefundNo, refund.getOutTradeNo()));
                applyRefundQuery(refund, result);
                stale = false;
            } catch (ChannelException e) {
                log.warn("退款查询失败，返回本地状态 outRefundNo={} code={}", outRefundNo, e.error().rawCode());
            }
            refund = requireRefund(outRefundNo);
        }
        PaymentOrder order = paymentRepository.findByOutTradeNo(refund.getOutTradeNo()).orElse(null);
        return new Dtos.RefundQueryData(PayViews.of(refund, order), stale);
    }

    @Transactional
    public Dtos.RetryRefundData retry(String outRefundNo, String callerAppId) {
        RefundOrder refund = requireRefund(outRefundNo);
        accessGuard.verify(paymentService.requireOrder(refund.getOutTradeNo()), callerAppId, "refund.retry");
        if (refund.getStatus() == RefundStatus.SUCCESS) {
            return new Dtos.RetryRefundData(
                    PayViews.of(refund, paymentRepository.findByOutTradeNo(refund.getOutTradeNo()).orElse(null)),
                    refund.getAttemptCount());
        }
        if (refund.getAttemptCount() >= MAX_RETRY_PER_DAY) {
            throw new ApiException(ApiCode.STATUS_NOT_ALLOWED, "同一退款单最多重试 3 次/天，请转人工处理");
        }
        refundRepository.casAttempt(outRefundNo,
                EnumSet.of(RefundStatus.FAIL, RefundStatus.PROCESSING, RefundStatus.APPLIED),
                RefundStatus.PROCESSING, Instant.now());
        recalculateOrder(refund.getOutTradeNo());
        PaymentOrder order = paymentService.requireOrder(refund.getOutTradeNo());
        try {
            RefundResult result = channelRegistry.adapter(refund.getChannel())
                    .refund(new RefundCommand(refund.getOutRefundNo(), refund.getOutTradeNo(),
                            order.getChannelTradeNo(), refund.getRefundAmount(), order.getPaidAmount(),
                            refund.getReason(), null));
            if (result.status() == RefundStatus.SUCCESS) {
                refundRepository.finish(outRefundNo, RefundStatus.SUCCESS, result.channelRefundNo(),
                        result.refundedAt() == null ? Instant.now() : result.refundedAt());
                recalculateOrder(refund.getOutTradeNo());
                publishRefund(RefundEvent.SUCCEEDED, outRefundNo);
            } else if (result.status() == RefundStatus.FAIL) {
                refundRepository.fail(outRefundNo, RefundStatus.FAIL, ApiCode.CHANNEL_FAILED.code(),
                        result.channelRefundNo());
                recalculateOrder(refund.getOutTradeNo());
                publishRefund(RefundEvent.FAILED, outRefundNo);
            }
        } catch (ChannelException e) {
            refundRepository.fail(outRefundNo, RefundStatus.FAIL, e.error().code().code(), null);
            publishRefund(RefundEvent.FAILED, outRefundNo);
            throw e.toApiException();
        }
        RefundOrder latest = requireRefund(outRefundNo);
        return new Dtos.RetryRefundData(
                PayViews.of(latest, paymentRepository.findByOutTradeNo(latest.getOutTradeNo()).orElse(null)),
                latest.getAttemptCount());
    }

    // ---------------------------------------------------------- 回调驱动
    @Transactional
    public void applyRefundNotify(NotifyResult notify) {
        RefundOrder refund = refundRepository.findByOutRefundNo(notify.outRefundNo()).orElseThrow(
                () -> new ApiException(ApiCode.ORDER_NOT_FOUND, "退款单不存在: " + notify.outRefundNo()));
        // 幂等短路必须在金额校验之前：多笔部分退款时，后一笔回调携带的累计 refund_fee 必然大于
        // 已完成退款单的单笔金额；若先比对金额，重复的累计口径回调会被误判 AMOUNT_MISMATCH 而重试到 DEAD。
        if (refund.getStatus() == RefundStatus.SUCCESS) {
            log.info("重复退款成功回调，忽略 outRefundNo={}", notify.outRefundNo());
            return;
        }
        if (notify.eventType() == com.graddu.rilapay.domain.enums.EventType.REFUND_SUCCEEDED) {
            // 回调侧的退款金额必须与本地退款单逐笔一致，否则拒绝（避免「小退大」或串单）。
            // 兼容口径：支付宝缺省字段时 refundAmount 可能是累计总退款额（send_back_fee 缺失），
            // 此时若累计额 == 本退款单已申请额 + 本笔，视为「重复回调携带累计值」，放行不拒绝。
            if (notify.refundAmount() > 0 && notify.refundAmount() != refund.getRefundAmount()) {
                long settled = refundRepository.sumRefundAmount(refund.getOutTradeNo(),
                        EnumSet.of(RefundStatus.PROCESSING, RefundStatus.SUCCESS));
                // 当前退款单若已是 PROCESSING，汇总里已包含本笔，不能重复相加
                if (refund.getStatus() == RefundStatus.PROCESSING) {
                    settled = Math.max(0L, settled - refund.getRefundAmount());
                }
                long cumulativeWithThis = settled + refund.getRefundAmount();
                if (notify.refundAmount() != cumulativeWithThis || settled <= 0) {
                    alertService.alert("REFUND_AMOUNT_MISMATCH", AlertService.CRITICAL, refund.getOutTradeNo(),
                            "退款回调金额与退款单不符，已拒绝处理",
                            AlertService.detail("outRefundNo", refund.getOutRefundNo(),
                                    "localRefundAmount", refund.getRefundAmount(),
                                    "channelRefundAmount", notify.refundAmount()));
                    throw new ApiException(ApiCode.AMOUNT_MISMATCH,
                            "退款回调金额与退款单不符: local=" + refund.getRefundAmount()
                                    + " channel=" + notify.refundAmount());
                }
                log.info("退款回调携带累计金额，按已退款总额放行 outRefundNo={} cumulative={}",
                        refund.getOutRefundNo(), notify.refundAmount());
            }
            if (notify.amount() > 0 && refund.getTotalAmount() > 0 && notify.amount() != refund.getTotalAmount()) {
                alertService.alert("REFUND_TOTAL_MISMATCH", AlertService.CRITICAL, refund.getOutTradeNo(),
                        "退款回调订单总额与本地不符，已拒绝处理",
                        AlertService.detail("outRefundNo", refund.getOutRefundNo(),
                                "localTotalAmount", refund.getTotalAmount(), "channelTotalAmount", notify.amount()));
                throw new ApiException(ApiCode.AMOUNT_MISMATCH,
                        "退款回调订单总额与本地不符: local=" + refund.getTotalAmount()
                                + " channel=" + notify.amount());
            }
            refundRepository.finish(refund.getOutRefundNo(), RefundStatus.SUCCESS,
                    notify.channelRefundNo(), notify.occurredAt());
            recalculateOrder(refund.getOutTradeNo());
            publishRefund(RefundEvent.SUCCEEDED, refund.getOutRefundNo());
            log.info("退款成功 outRefundNo={} amount={}", notify.outRefundNo(), notify.refundAmount());
            return;
        }
        if (notify.eventType() == com.graddu.rilapay.domain.enums.EventType.REFUND_FAILED) {
            refundRepository.fail(refund.getOutRefundNo(), RefundStatus.FAIL, ApiCode.CHANNEL_FAILED.code(),
                    notify.channelRefundNo());
            recalculateOrder(refund.getOutTradeNo());
            publishRefund(RefundEvent.FAILED, refund.getOutRefundNo());
        }
    }

    private void applyRefundQuery(RefundOrder refund, RefundQueryResult result) {
        if (result.refundAmount() > 0 && result.refundAmount() != refund.getRefundAmount()) {
            alertService.alert("REFUND_AMOUNT_MISMATCH", AlertService.CRITICAL, refund.getOutTradeNo(),
                    "退款查单金额与退款单不符，已忽略本次结果",
                    AlertService.detail("outRefundNo", refund.getOutRefundNo(),
                            "localRefundAmount", refund.getRefundAmount(),
                            "channelRefundAmount", result.refundAmount(),
                            "source", "CHANNEL_QUERY"));
            return;
        }
        if (result.status() == RefundStatus.SUCCESS && refund.getStatus() != RefundStatus.SUCCESS) {
            refundRepository.finish(refund.getOutRefundNo(), RefundStatus.SUCCESS, result.channelRefundNo(),
                    result.refundedAt() == null ? Instant.now() : result.refundedAt());
            recalculateOrder(refund.getOutTradeNo());
            publishRefund(RefundEvent.SUCCEEDED, refund.getOutRefundNo());
        } else if (result.status() == RefundStatus.FAIL && refund.getStatus() != RefundStatus.FAIL) {
            refundRepository.fail(refund.getOutRefundNo(), RefundStatus.FAIL,
                    ApiCode.CHANNEL_FAILED.code(), result.channelRefundNo());
            recalculateOrder(refund.getOutTradeNo());
            publishRefund(RefundEvent.FAILED, refund.getOutRefundNo());
        }
    }

    /**
     * 退款补偿：以渠道查询结果纠正本地状态（与支付侧查单补偿对称，01 §2.7 第 4 条）。
     * 返回是否发生了状态纠正。
     */
    @Transactional
    public boolean compensate(String outRefundNo) {
        RefundOrder refund = requireRefund(outRefundNo);
        if (refund.getStatus().isFinal()) {
            return false;
        }
        try {
            RefundQueryResult result = channelRegistry.adapter(refund.getChannel())
                    .queryRefund(new RefundQueryCommand(outRefundNo, refund.getOutTradeNo()));
            applyRefundQuery(refund, result);
        } catch (ChannelException e) {
            log.warn("退款补偿查询失败 outRefundNo={} code={}", outRefundNo, e.error().rawCode());
            return false;
        }
        return requireRefund(outRefundNo).getStatus() != refund.getStatus();
    }

    /** 超时仍处于 PROCESSING 的退款单，交给补偿任务查单纠偏。 */
    public List<RefundOrder> pendingForCompensation(int timeoutSeconds) {
        return refundRepository.findTop100ByStatusInAndCreatedAtBeforeOrderByCreatedAtAsc(
                EnumSet.of(RefundStatus.PROCESSING), Instant.now().minusSeconds(timeoutSeconds));
    }

    /** 重算支付单累计退款额与状态：全额退完 → REFUNDED，否则 REFUNDING / PAID。 */
    @Transactional
    public void recalculateOrder(String outTradeNo) {
        PaymentOrder order = paymentRepository.findByOutTradeNo(outTradeNo).orElse(null);
        if (order == null) {
            return;
        }
        long refunded = refundRepository.sumRefundAmount(outTradeNo,
                EnumSet.of(RefundStatus.PROCESSING, RefundStatus.SUCCESS));
        PaymentStatus target;
        if (refunded >= order.getPaidAmount() && refunded > 0) {
            target = PaymentStatus.REFUNDED;
        } else if (refunded > 0) {
            target = PaymentStatus.REFUNDING;
        } else {
            target = PaymentStatus.PAID;
        }
        paymentRepository.updateRefunded(outTradeNo, refunded, target);
    }

    private void publishRefund(RefundEvent event, String outRefundNo) {
        Metrics.inc(event == RefundEvent.SUCCEEDED ? Metrics.REFUND_SUCCEEDED : Metrics.REFUND_FAILED);
        RefundOrder refund = refundRepository.findByOutRefundNo(outRefundNo).orElse(null);
        if (refund == null) {
            return;
        }
        PaymentOrder order = paymentRepository.findByOutTradeNo(refund.getOutTradeNo()).orElse(null);
        Map<String, Object> extra = event == RefundEvent.FAILED
                ? Map.of("failCode", refund.getFailCode() == null ? ApiCode.CHANNEL_FAILED.code() : refund.getFailCode())
                : Map.of();
        eventService.publish(event == RefundEvent.SUCCEEDED
                        ? com.graddu.rilapay.domain.enums.EventType.REFUND_SUCCEEDED
                        : com.graddu.rilapay.domain.enums.EventType.REFUND_FAILED,
                order, refund, extra);
    }

    private enum RefundEvent {
        SUCCEEDED, FAILED
    }

    public RefundOrder requireRefund(String outRefundNo) {
        return refundRepository.findByOutRefundNo(outRefundNo)
                .orElseThrow(() -> new ApiException(ApiCode.ORDER_NOT_FOUND, "退款单不存在: " + outRefundNo));
    }

    public List<RefundOrder> listByOrder(String outTradeNo) {
        return refundRepository.findByOutTradeNo(outTradeNo);
    }

    public List<RefundOrder> recent() {
        return refundRepository.findAll();
    }
}
