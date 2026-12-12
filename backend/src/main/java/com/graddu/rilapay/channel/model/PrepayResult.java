package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.NextAction;

import java.util.Map;

public record PrepayResult(
        NextAction nextAction,
        Map<String, Object> channelParams,
        String channelTradeNo,
        String rawResponse
) {
}
