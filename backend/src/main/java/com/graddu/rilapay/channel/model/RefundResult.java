package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.RefundStatus;

import java.time.Instant;

public record RefundResult(
        RefundStatus status,
        String channelRefundNo,
        Instant refundedAt,
        String rawStatus,
        String rawResponse
) {
}
