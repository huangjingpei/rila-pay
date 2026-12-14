package com.graddu.rilapay.config;

import com.graddu.rilapay.api.CallbackGuard;
import com.graddu.rilapay.domain.service.AlertService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动安全自检：把「配置缺失」变成**可见的告警**，而不是静默放行。
 * 只写告警（alert_record + ERROR/WARN 日志），不阻塞启动 —— 交付环境经常先跑通再加白名单。
 */
@Slf4j
@Component
public class SecurityStartupCheck {

    private static final String DEFAULT_EVENT_SECRET = "dev-event-secret-change-me";

    private final RilapayProperties properties;
    private final AlertService alertService;
    private final ChannelRegistry channelRegistry;
    private final CallbackGuard callbackGuard;

    public SecurityStartupCheck(RilapayProperties properties, AlertService alertService,
                                ChannelRegistry channelRegistry, CallbackGuard callbackGuard) {
        this.properties = properties;
        this.alertService = alertService;
        this.channelRegistry = channelRegistry;
        this.callbackGuard = callbackGuard;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        List<String> whitelist = callbackGuard.effectiveWhitelist();
        if (whitelist.isEmpty()) {
            alertService.alertOnce(CallbackGuard.ALERT_TYPE_MISSING, CallbackGuard.ALERT_TYPE_MISSING,
                    AlertService.WARN,
                    "未配置回调来源 IP 白名单（RILAPAY_NOTIFY_IP_WHITELIST），回调仅依赖验签放行",
                    null);
        }
        if (DEFAULT_EVENT_SECRET.equals(properties.getSecurity().getEventSecret())) {
            alertService.alertOnce("EVENT_SECRET_DEFAULT", "EVENT_SECRET_DEFAULT", AlertService.WARN,
                    "事件推送仍在使用默认密钥，生产必须设置 RILAPAY_EVENT_SECRET", null);
        }
        if (!properties.getSecurity().isApiSignatureEnabled()) {
            alertService.alertOnce("API_SIGNATURE_DISABLED", "API_SIGNATURE_DISABLED", AlertService.WARN,
                    "调用方请求签名（X-Signature）未开启，仅有时间戳 + nonce 防重放", null);
        }
        boolean anyReal = channelRegistry.all().stream()
                .anyMatch(runtime -> runtime.mode().producesRealMoney());
        if (!anyReal) {
            log.warn("当前没有产生真实资金的渠道（全部为 MOCK/SANDBOX），不会进对公账户。渠道状态：{}",
                    channelRegistry.modeSummary());
        }
        channelRegistry.all().stream()
                .filter(runtime -> runtime.mode() == com.graddu.rilapay.domain.enums.ChannelMode.SANDBOX)
                .findFirst()
                .ifPresent(runtime -> alertService.alertOnce("CHANNEL_SANDBOX", "CHANNEL_SANDBOX",
                        AlertService.WARN,
                        "渠道 " + runtime.channel() + " 处于官方沙箱模式：接口与回调真实，但资金虚拟，"
                                + "收款不会进入对公账户。测完后把 ALIPAY_SANDBOX 改回 false 再切生产。", null));
        log.info("启动安全自检完成：渠道={} 回调IP白名单={} 请求验签={}", channelRegistry.modeSummary(),
                whitelist.isEmpty() ? "未配置(已告警)" : whitelist,
                properties.getSecurity().isApiSignatureEnabled() ? "开" : "关(已告警)");
    }
}
