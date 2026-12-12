package com.graddu.rilapay.api;

import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.domain.service.NotifyService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台回调入口（02 §2.8 / §2.9）：路径固定 /v1/notify/{channel}，不参与统一包络与验签过滤器。
 * 微信：2xx + {"code":"SUCCESS"} 表示已处理；支付宝：纯文本 success 表示成功。
 */
@Slf4j
@RestController
public class NotifyApiController {

    private final NotifyService notifyService;
    private final CallbackGuard callbackGuard;

    public NotifyApiController(NotifyService notifyService, CallbackGuard callbackGuard) {
        this.notifyService = notifyService;
        this.callbackGuard = callbackGuard;
    }

    @PostMapping(value = "/v1/notify/wechat", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> wechat(HttpServletRequest request,
                                                     @RequestBody(required = false) String body) {
        Map<String, String> headers = headersOf(request);
        try {
            callbackGuard.verifySource(request, "WECHAT");
            notifyService.handle(com.graddu.rilapay.domain.enums.Channel.WECHAT, headers, body, "application/json");
            return ResponseEntity.ok(Map.of("code", "SUCCESS", "message", "成功"));
        } catch (ApiException e) {
            log.warn("微信回调处理失败 code={} msg={}", e.getApiCode().code(), e.getMessage());
            Map<String, Object> fail = new LinkedHashMap<>();
            fail.put("code", "FAIL");
            fail.put("message", e.getMessage());
            return ResponseEntity.status(notifyStatus(e)).body(fail);
        }
    }

    @PostMapping(value = "/v1/notify/alipay", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> alipay(HttpServletRequest request,
                                         @RequestBody(required = false) String body) {
        Map<String, String> headers = headersOf(request);
        try {
            callbackGuard.verifySource(request, "ALIPAY");
            notifyService.handle(com.graddu.rilapay.domain.enums.Channel.ALIPAY, headers,
                    body, "application/x-www-form-urlencoded");
            return ResponseEntity.ok("success");
        } catch (ApiException e) {
            log.warn("支付宝回调处理失败 code={} msg={}", e.getApiCode().code(), e.getMessage());
            return ResponseEntity.status(notifyStatus(e)).body("fail");
        }
    }

    /** 平台回调失败必须返回非 2xx，平台才会重试；成功类错误统一 400，系统错误 500。 */
    private int notifyStatus(ApiException e) {
        return e.getApiCode() == com.graddu.rilapay.common.ApiCode.SYSTEM_ERROR
                || e.getApiCode() == com.graddu.rilapay.common.ApiCode.DEPENDENCY_UNAVAILABLE ? 500 : 400;
    }

    private Map<String, String> headersOf(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        var names = request.getHeaderNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            headers.put(name, request.getHeader(name));
        }
        return headers;
    }
}
