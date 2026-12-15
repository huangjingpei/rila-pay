package com.graddu.rilapay;

import com.graddu.rilapay.api.CallbackGuard;
import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.config.ChannelRuntime;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.config.SecurityStartupCheck;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.service.AlertService;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 启动自检 production-hardening fail-fast 开关测试。
 */
class SecurityStartupCheckTest {

    @Test
    void hardeningOff_doesNotFailEvenWithDangerousConfig() {
        RilapayProperties properties = dangerousProperties();
        properties.getSecurity().setProductionHardening(false);
        properties.setChannelMode("real");

        assertThatCode(() -> check(properties, registry(runtime(Channel.ALIPAY, ChannelMode.SANDBOX))))
                .doesNotThrowAnyException();
    }

    @Test
    void hardeningOnRealMode_collectsAllDangerousSecurityViolations() {
        RilapayProperties properties = dangerousProperties();
        properties.getSecurity().setProductionHardening(true);
        properties.setChannelMode("real");

        assertThatThrownBy(() -> check(properties,
                registry(runtime(Channel.ALIPAY, ChannelMode.REAL), runtime(Channel.WECHAT, ChannelMode.REAL))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("共 3 项")
                .hasMessageContaining("白名单")
                .hasMessageContaining("默认密钥")
                .hasMessageContaining("验签");
    }

    @Test
    void hardeningOnRealMode_rejectsNonRealChannels() {
        RilapayProperties properties = safeProperties();
        properties.getSecurity().setProductionHardening(true);
        properties.setChannelMode("real");

        assertThatThrownBy(() -> check(properties,
                registry(runtime(Channel.ALIPAY, ChannelMode.SANDBOX), runtime(Channel.WECHAT, ChannelMode.MOCK))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("共 2 项")
                .hasMessageContaining("ALIPAY")
                .hasMessageContaining("SANDBOX")
                .hasMessageContaining("WECHAT")
                .hasMessageContaining("MOCK");
    }

    @Test
    void hardeningOnAutoMode_onlyAlertsWithoutFailingStartup() {
        RilapayProperties properties = dangerousProperties();
        properties.getSecurity().setProductionHardening(true);
        properties.setChannelMode("auto");

        assertThatCode(() -> check(properties,
                registry(runtime(Channel.ALIPAY, ChannelMode.MOCK), runtime(Channel.WECHAT, ChannelMode.MOCK))))
                .doesNotThrowAnyException();
    }

    @Test
    void hardeningOnRealMode_passesWhenConfigSafeAndAllChannelsReal() {
        RilapayProperties properties = safeProperties();
        properties.getSecurity().setProductionHardening(true);
        properties.setChannelMode("real");

        assertThatCode(() -> check(properties,
                registry(runtime(Channel.ALIPAY, ChannelMode.REAL), runtime(Channel.WECHAT, ChannelMode.REAL))))
                .doesNotThrowAnyException();
    }

    private void check(RilapayProperties properties, ChannelRegistry registry) {
        AlertService alertService = mock(AlertService.class);
        CallbackGuard callbackGuard = new CallbackGuard(properties, alertService);
        new SecurityStartupCheck(properties, alertService, registry, callbackGuard).check();
    }

    /** 全部危险项：默认密钥 + 白名单空 + 验签关闭。 */
    private RilapayProperties dangerousProperties() {
        RilapayProperties properties = new RilapayProperties();
        properties.getSecurity().setEventSecret("dev-event-secret-change-me");
        properties.getSecurity().setNotifyIpWhitelist(List.of());
        properties.getSecurity().setApiSignatureEnabled(false);
        return properties;
    }

    private RilapayProperties safeProperties() {
        RilapayProperties properties = new RilapayProperties();
        properties.getSecurity().setEventSecret("prod-event-secret-0123456789abcdef");
        properties.getSecurity().setNotifyIpWhitelist(List.of("127.0.0.1"));
        properties.getSecurity().setApiSignatureEnabled(true);
        return properties;
    }

    private ChannelRegistry registry(ChannelRuntime... runtimes) {
        ChannelRegistry registry = mock(ChannelRegistry.class);
        List<ChannelRuntime> list = Arrays.asList(runtimes);
        when(registry.all()).thenReturn(list);
        when(registry.modeSummary()).thenReturn(list.stream()
                .map(r -> r.channel() + "=" + r.mode())
                .collect(Collectors.joining(",")));
        return registry;
    }

    private ChannelRuntime runtime(Channel channel, ChannelMode mode) {
        return new ChannelRuntime(channel, mode, mode == ChannelMode.REAL, List.of(), "test",
                mock(PaymentChannelAdapter.class));
    }
}
