package com.graddu.rilapay.channel.model;

public record RefundCommand(
        String outRefundNo,
        String outTradeNo,
        String channelTradeNo,
        long refundAmount,
        long totalAmount,
        String reason,
        String notifyUrl
) {
}
