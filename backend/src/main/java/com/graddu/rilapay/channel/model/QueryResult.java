package com.graddu.rilapay.channel.model;

import java.time.Instant;

public record QueryResult(
        boolean paid,
        boolean closed,
        String channelTradeNo,
        long paidAmount,
        Instant paidAt,
        String rawStatus,
        String rawResponse
) {
    public static QueryResult notPaid(String rawStatus) {
        return new QueryResult(false, false, null, 0L, null, rawStatus, null);
    }
}
