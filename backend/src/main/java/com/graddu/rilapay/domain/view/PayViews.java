package com.graddu.rilapay.domain.view;

import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.entity.RefundOrder;
import com.google.gson.reflect.TypeToken;

import java.util.LinkedHashMap;
import java.util.Map;

public final class PayViews {

    private PayViews() {
    }

    public static Views.PaymentView of(PaymentOrder order) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (order.getChannelParamsJson() != null && !order.getChannelParamsJson().isBlank()) {
            try {
                params = Json.fromJson(order.getChannelParamsJson(),
                        new TypeToken<LinkedHashMap<String, Object>>() {
                        }.getType());
            } catch (Exception ignored) {
                params = new LinkedHashMap<>();
            }
        }
        return new Views.PaymentView(
                order.getOutTradeNo(),
                order.getChannel(),
                order.getScene(),
                order.getStatus(),
                order.getAmount(),
                order.getPaidAmount(),
                order.getRefundedAmount(),
                order.getChannelTradeNo(),
                Times.iso(order.getExpireAt()),
                Times.iso(order.getCreatedAt()),
                Times.iso(order.getPaidAt()),
                order.getNextAction() == null ? com.graddu.rilapay.domain.enums.NextAction.NONE : order.getNextAction(),
                params,
                order.getChannelMode() == null ? null : order.getChannelMode().name()
        );
    }

    public static Views.RefundView of(RefundOrder refund, PaymentOrder payment) {
        return new Views.RefundView(
                refund.getOutRefundNo(),
                refund.getOutTradeNo(),
                refund.getChannel(),
                refund.getStatus(),
                refund.getRefundAmount(),
                refund.getTotalAmount(),
                payment != null ? payment.getRefundedAmount() : refund.getRefundAmount(),
                refund.getChannelRefundNo(),
                Times.iso(refund.getCreatedAt()),
                Times.iso(refund.getRefundedAt()),
                refund.getFailCode()
        );
    }
}
