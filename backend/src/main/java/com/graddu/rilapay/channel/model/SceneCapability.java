package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.Scene;

import java.util.List;

public record SceneCapability(
        Scene scene,
        boolean available,
        String productName,
        long minAmount,
        long maxAmount,
        List<String> requiredFields,
        boolean supportsPartialRefund,
        String reasonCode,
        String reasonMessage
) {
}
