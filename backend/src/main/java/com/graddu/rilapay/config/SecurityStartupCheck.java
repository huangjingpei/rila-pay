package com.graddu.rilapay.config;

import com.graddu.rilapay.api.CallbackGuard;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.service.AlertService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 启动安全自检：把「配置缺失」变成**可见的告警**，而不是静默放行。
 *
 * <p>默认只写告警（alert_record + ERROR/WARN 日志），不阻塞启动 —— 交付环境经常先跑通再加白名单。
 * 打开 {@code rilapay.security.production-hardening} 且 {@code channel-mode=real} 时升级为
 * fail-fast：收集全部危险项后一次性抛异常拒绝启动（不会重启一次才暴露下一项）。</p>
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
        boolean hardeningRequested = properties.getSecurity().isProductionHardening();
        String requestedMode = properties.getChannelMode() == null ? "" : properties.getChannelMode().trim();
        boolean enforceReal = hardeningRequested && "real".equalsIgnoreCase(requestedMode);
        List<String> violations = new ArrayList<>();

        List<String> whitelist = callbackGuard.effectiveWhitelist();
        if (whitelist.isEmpty()) {
            String message = "未配置回调来源 IP 白名单（RILAPAY_NOTIFY_IP_WHITELIST），回调仅依赖验签放行";
            alertService.alertOnce(CallbackGuard.ALERT_TYPE_MISSING, CallbackGuard.ALERT_TYPE_MISSING,
                    AlertService.WARN, message, null);
            violations.add(message);
        }
        if (DEFAULT_EVENT_SECRET.equals(properties.getSecurity().getEventSecret())) {
            String message = "事件推送仍在使用默认密钥，生产必须设置 RILAPAY_EVENT_SECRET";
            alertService.alertOnce("EVENT_SECRET_DEFAULT", "EVENT_SECRET_DEFAULT", AlertService.WARN,
                    message, null);
            violations.add(message);
        }
        if (!properties.getSecurity().isApiSignatureEnabled()) {
            String message = "调用方请求签名（X-Signature）未开启，仅有时间戳 + nonce 防重放";
            alertService.alertOnce("API_SIGNATURE_DISABLED", "API_SIGNATURE_DISABLED", AlertService.WARN,
                    message, null);
            violations.add(message);
        }
        boolean anyReal = channelRegistry.all().stream()
                .anyMatch(runtime -> runtime.mode().producesRealMoney());
        if (!anyReal) {
            log.warn("当前没有产生真实资金的渠道（全部为 MOCK/SANDBOX），不会进对公账户。渠道状态：{}",
                    channelRegistry.modeSummary());
        }
        channelRegistry.all().stream()
                .filter(runtime -> runtime.mode() == ChannelMode.SANDBOX)
                .findFirst()
                .ifPresent(runtime -> alertService.alertOnce("CHANNEL_SANDBOX", "CHANNEL_SANDBOX",
                        AlertService.WARN,
                        "渠道 " + runtime.channel() + " 处于官方沙箱模式：接口与回调真实，但资金虚拟，"
                                + "收款不会进入对公账户。测完后把 ALIPAY_SANDBOX 改回 false 再切生产。", null));

        if (enforceReal) {
            channelRegistry.all().stream()
                    .filter(runtime -> runtime.mode() != ChannelMode.REAL)
                    .forEach(runtime -> {
                        String message = "渠道 " + runtime.channel() + " 当前模式为 " + runtime.mode()
                                + "，channel-mode=real 要求所有渠道为 REAL";
                        alertService.alertOnce("CHANNEL_NOT_REAL_" + runtime.channel(),
                                "CHANNEL_NOT_REAL_" + runtime.channel(), AlertService.WARN, message, null);
                        violations.add(message);
                    });
            if (!violations.isEmpty()) {
                log.error("生产加固（fail-fast）校验失败，拒绝启动，共 {} 项：{}",
                        violations.size(), violations);
                throw new IllegalStateException("生产加固校验失败，拒绝启动（共 " + violations.size()
                        + " 项）：" + String.join("；", violations));
            }
        } else if (hardeningRequested) {
            log.warn("production-hardening=true 但 channel-mode={} 不是 real，fail-fast 不生效（仅告警）",
                    requestedMode.isEmpty() ? "(空)" : requestedMode);
        }
        log.info("启动安全自检完成：生产加固={} 渠道={} 回调IP白名单={} 请求验签={}",
                enforceReal ? "fail-fast" : "仅告警(开关=" + hardeningRequested + ")",
                channelRegistry.modeSummary(),
                whitelist.isEmpty() ? "未配置(已告警)" : whitelist,
                properties.getSecurity().isApiSignatureEnabled() ? "开" : "关(已告警)");
    }
}
