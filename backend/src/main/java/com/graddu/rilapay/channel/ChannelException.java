package com.graddu.rilapay.channel;

import com.graddu.rilapay.common.ApiException;

public class ChannelException extends RuntimeException {

    private final ChannelError error;

    public ChannelException(ChannelError error) {
        super(error.rawMessage() == null ? error.code().message() : error.rawMessage());
        this.error = error;
    }

    public ChannelError error() {
        return error;
    }

    public ApiException toApiException() {
        return new ApiException(error.code(), error.code().message())
                .withDiagnostic("channelCode", error.rawCode())
                .withDiagnostic("channelMessage", error.rawMessage());
    }
}
