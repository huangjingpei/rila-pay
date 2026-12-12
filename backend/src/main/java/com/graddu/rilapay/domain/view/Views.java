package com.graddu.rilapay.domain.view;

import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.NextAction;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.enums.Scene;

import java.util.Map;

/**
 * 对外统一视图（02 文档 §2.1 / §2.5 字段口径）。
 */
public final class Views {

    private Views() {
    }

    public record PaymentView(
            String outTradeNo,
            Channel channel,
            Scene scene,
            PaymentStatus status,
            long amount,
            long paidAmount,
            long refundedAmount,
            String channelTradeNo,
            String expireAt,
            String createdAt,
            String paidAt,
            NextAction nextAction,
            Map<String, Object> channelParams,
            String channelMode
    ) {
    }

    public record RefundView(
            String outRefundNo,
            String outTradeNo,
            Channel channel,
            RefundStatus status,
            long refundAmount,
            long totalAmount,
            long refundedAmount,
            String channelRefundNo,
            String createdAt,
            String refundedAt,
            String failCode
    ) {
    }
}
