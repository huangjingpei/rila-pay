package com.graddu.rilapay.common;

import com.graddu.rilapay.domain.enums.Channel;
import lombok.Getter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 业务异常：最终被 GlobalExceptionHandler 转成统一包络。
 */
@Getter
public class ApiException extends RuntimeException {

    private final ApiCode apiCode;
    private final Channel channel;
    private final Map<String, Object> diagnostics = new LinkedHashMap<>();

    public ApiException(ApiCode apiCode) {
        this(apiCode, apiCode.message(), null);
    }

    public ApiException(ApiCode apiCode, String message) {
        this(apiCode, message, null);
    }

    public ApiException(ApiCode apiCode, String message, Channel channel) {
        super(message);
        this.apiCode = apiCode;
        this.channel = channel;
    }

    public ApiException withDiagnostic(String key, Object value) {
        if (value != null) {
            diagnostics.put(key, value);
        }
        return this;
    }

    public static ApiException of(ApiCode code, Channel channel) {
        return new ApiException(code, code.message(), channel);
    }
}
