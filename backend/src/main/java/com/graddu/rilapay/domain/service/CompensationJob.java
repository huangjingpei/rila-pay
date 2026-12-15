package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 查单补偿任务：回调可能丢失，补偿是必需品而不是优化项（01 §2.7 第 4 条）。
 */
@Slf4j
@Component
public class CompensationJob {

    private final RilapayProperties properties;
    private final PaymentService paymentService;

    public CompensationJob(RilapayProperties properties, PaymentService paymentService) {
        this.properties = properties;
        this.paymentService = paymentService;
    }

    @Scheduled(initialDelayString = "20000", fixedDelayString = "${rilapay.compensation.scan-interval-ms:15000}")
    public void scan() {
        if (!properties.getCompensation().isEnabled()) {
            return;
        }
        for (PaymentOrder order : paymentService.pendingForCompensation(
                properties.getCompensation().getPayingTimeoutSeconds())) {
            try {
                var result = paymentService.sync(order.getOutTradeNo(), null);
                if (result.changed()) {
                    log.info("补偿查单纠正状态 outTradeNo={} {} -> {}", order.getOutTradeNo(),
                            result.previousStatus(), result.payment().status());
                }
            } catch (Exception e) {
                log.warn("补偿查单失败 outTradeNo={}: {}", order.getOutTradeNo(), e.getMessage());
            }
        }
        for (PaymentOrder order : paymentService.expiredUnpaid()) {
            try {
                var closed = paymentService.close(order.getOutTradeNo(), "TIMEOUT", null);
                if (closed.closed()) {
                    log.info("超时关单 outTradeNo={}", order.getOutTradeNo());
                }
            } catch (Exception e) {
                log.warn("超时关单失败 outTradeNo={}: {}", order.getOutTradeNo(), e.getMessage());
            }
        }
    }
}
