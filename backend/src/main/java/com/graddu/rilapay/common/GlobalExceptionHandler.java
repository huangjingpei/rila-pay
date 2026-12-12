package com.graddu.rilapay.common;

import com.graddu.rilapay.domain.enums.Channel;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> handleApi(ApiException e) {
        Map<String, Object> data = e.getDiagnostics().isEmpty() ? null : new LinkedHashMap<>(e.getDiagnostics());
        ApiResponse<Map<String, Object>> body = ApiResponse.fail(e.getApiCode(), e.getMessage(),
                e.getChannel(), RequestContext.requestId(), RequestContext.traceId(), data);
        return ResponseEntity.status(e.getApiCode().httpStatus()).body(body);
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            IllegalArgumentException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception e) {
        String message = e instanceof MethodArgumentNotValidException manv && manv.getBindingResult().hasErrors()
                ? manv.getBindingResult().getAllErrors().get(0).getDefaultMessage()
                : "参数缺失或非法";
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.fail(ApiCode.PARAM_INVALID, message, null,
                        RequestContext.requestId(), RequestContext.traceId(), null));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotFound(NoResourceFoundException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.fail(ApiCode.PARAM_INVALID, "路径不存在: " + request.getRequestURI(), null,
                        RequestContext.requestId(), RequestContext.traceId(), null));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleOther(Exception e) {
        log.error("未处理异常 requestId={} traceId={}", RequestContext.requestId(), RequestContext.traceId(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ApiCode.SYSTEM_ERROR, null, null,
                        RequestContext.requestId(), RequestContext.traceId(), null));
    }

    public static Channel channelOf(String channel) {
        try {
            return Channel.valueOf(channel);
        } catch (Exception e) {
            return null;
        }
    }
}
