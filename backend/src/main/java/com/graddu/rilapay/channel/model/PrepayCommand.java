package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.Scene;

import java.time.Instant;

/**
 * 统一下单命令（适配层输入，不含任何渠道 DTO）。
 */
public record PrepayCommand(
        String outTradeNo,
        Scene scene,
        long amount,
        String currency,
        String subject,
        String description,
        Instant expireAt,
        String clientIp,
        String openId,
        String appId,
        String attach,
        String returnUrl,
        String notifyUrl
) {
}
