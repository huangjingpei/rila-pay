package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.EventType;

import java.time.Instant;

/**
 * 归一化后的平台回调（验签/解密/字段映射之后的结果）。
 * {@code currency} 为渠道回传的币种；回调侧必须与订单币种比对（01 §2.7 金额与币种校验）。
 */
public record NotifyResult(
        String eventId,
        String rawEventType,
        EventType eventType,
        String outTradeNo,
        String outRefundNo,
        String channelTradeNo,
        String channelRefundNo,
        long amount,
        long refundAmount,
        Instant occurredAt,
        String payMethod,
        String payerOpenId,
        String channelStatus,
        String rawPayload,
        String currency
) {

    /** 兼容不携带币种的渠道（支付宝回调无 currency 字段，币种固定 CNY）。 */
    public NotifyResult(String eventId, String rawEventType, EventType eventType, String outTradeNo,
                        String outRefundNo, String channelTradeNo, String channelRefundNo, long amount,
                        long refundAmount, Instant occurredAt, String payMethod, String payerOpenId,
                        String channelStatus, String rawPayload) {
        this(eventId, rawEventType, eventType, outTradeNo, outRefundNo, channelTradeNo, channelRefundNo, amount,
                refundAmount, occurredAt, payMethod, payerOpenId, channelStatus, rawPayload, "CNY");
    }

    public String currencyOrDefault() {
        return currency == null || currency.isBlank() ? "CNY" : currency.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
