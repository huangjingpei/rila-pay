package com.graddu.rilapay.channel;

import com.graddu.rilapay.common.ApiCode;

public record ChannelError(ApiCode code, String rawCode, String rawMessage) {

    public static ChannelError of(ApiCode code, String rawCode, String rawMessage) {
        return new ChannelError(code, rawCode, rawMessage);
    }
}
