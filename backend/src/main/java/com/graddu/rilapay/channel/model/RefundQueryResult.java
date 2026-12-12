package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.RefundStatus;

import java.time.Instant;

public record RefundQueryResult(
        RefundStatus status,
        String channelRefundNo,
        long refundAmount,
        Instant refundedAt,
        String rawStatus
) {
}
