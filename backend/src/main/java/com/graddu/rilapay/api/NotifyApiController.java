package com.graddu.rilapay.api;

import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.domain.enums.Channel;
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
 * 成功/失败应答体由各渠道适配器给出，控制器不再按渠道写死格式。
 */
@Slf4j
@RestController
public class NotifyApiController {

    private final NotifyService notifyService;
    private final CallbackGuard callbackGuard;
    private final ChannelRegistry channelRegistry;

    public NotifyApiController(NotifyService notifyService, CallbackGuard callbackGuard,
                               ChannelRegistry channelRegistry) {
        this.notifyService = notifyService;
        this.callbackGuard = callbackGuard;
        this.channelRegistry = channelRegistry;
    }

    @PostMapping(value = "/v1/notify/wechat", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> wechat(HttpServletRequest request,
                                         @RequestBody(required = false) String body) {
        Map<String, String> headers = headersOf(request);
        PaymentChannelAdapter adapter = channelRegistry.adapter(Channel.WECHAT);
        try {
            callbackGuard.verifySource(request, "WECHAT");
            notifyService.handle(Channel.WECHAT, headers, body, "application/json");
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(adapter.notifySuccessBody());
        } catch (ApiException e) {
            log.warn("微信回调处理失败 code={} msg={}", e.getApiCode().code(), e.getMessage());
            return ResponseEntity.status(notifyStatus(e)).contentType(MediaType.APPLICATION_JSON)
                    .body(adapter.notifyFailBody(e.getMessage()));
        }
    }

    @PostMapping(value = "/v1/notify/alipay", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> alipay(HttpServletRequest request,
                                         @RequestBody(required = false) String body) {
        Map<String, String> headers = headersOf(request);
        PaymentChannelAdapter adapter = channelRegistry.adapter(Channel.ALIPAY);
        try {
            callbackGuard.verifySource(request, "ALIPAY");
            notifyService.handle(Channel.ALIPAY, headers, body, "application/x-www-form-urlencoded");
            return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(adapter.notifySuccessBody());
        } catch (ApiException e) {
            log.warn("支付宝回调处理失败 code={} msg={}", e.getApiCode().code(), e.getMessage());
            return ResponseEntity.status(notifyStatus(e)).contentType(MediaType.TEXT_PLAIN)
                    .body(adapter.notifyFailBody(e.getMessage()));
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
