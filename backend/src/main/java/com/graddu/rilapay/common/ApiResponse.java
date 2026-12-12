package com.graddu.rilapay.common;

import com.graddu.rilapay.domain.enums.Channel;

/**
 * 统一响应包络（02 文档 §1.3）。
 */
public record ApiResponse<T>(
        boolean success,
        String code,
        String message,
        String requestId,
        String traceId,
        Channel channel,
        T data
) {

    public static <T> ApiResponse<T> ok(T data, Channel channel, String requestId, String traceId) {
        return new ApiResponse<>(true, ApiCode.SUCCESS.code(), ApiCode.SUCCESS.message(),
                requestId, traceId, channel, data);
    }

    public static <T> ApiResponse<T> fail(ApiCode apiCode, String messageOverride,
                                          Channel channel, String requestId, String traceId, T data) {
        return new ApiResponse<>(false, apiCode.code(),
                messageOverride == null ? apiCode.message() : messageOverride,
                requestId, traceId, channel, data);
    }
}
