package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.entity.RefundOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 退款补偿任务：退款成功回调可能丢失，本地不能永久停在 PROCESSING（01 §2.7 第 4 条 / §1.4 主动补偿）。
 * 与支付侧 {@link CompensationJob} 对称：超时未终态的退款单主动查单纠偏。
 */
@Slf4j
@Component
public class RefundCompensationJob {

    private final RilapayProperties properties;
    private final RefundService refundService;

    public RefundCompensationJob(RilapayProperties properties, RefundService refundService) {
        this.properties = properties;
        this.refundService = refundService;
    }

    @Scheduled(initialDelayString = "25000", fixedDelayString = "${rilapay.compensation.scan-interval-ms:15000}")
    public void scan() {
        if (!properties.getCompensation().isEnabled()) {
            return;
        }
        for (RefundOrder refund : refundService.pendingForCompensation(
                properties.getCompensation().getRefundTimeoutSeconds())) {
            try {
                if (refundService.compensate(refund.getOutRefundNo())) {
                    log.info("补偿查单纠正退款状态 outRefundNo={} {} -> {}", refund.getOutRefundNo(),
                            refund.getStatus(), refundService.requireRefund(refund.getOutRefundNo()).getStatus());
                }
            } catch (Exception e) {
                log.warn("补偿查单失败 outRefundNo={}: {}", refund.getOutRefundNo(), e.getMessage());
            }
        }
    }
}
