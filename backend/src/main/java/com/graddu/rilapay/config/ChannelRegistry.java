package com.graddu.rilapay.config;

import com.graddu.rilapay.channel.GuardedChannelAdapter;
import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.channel.alipay.AlipayAdapter;
import com.graddu.rilapay.channel.mock.MockChannelAdapter;
import com.graddu.rilapay.channel.mock.MockLedger;
import com.graddu.rilapay.channel.mock.MockPlatform;
import com.graddu.rilapay.channel.model.ChannelCapability;
import com.graddu.rilapay.channel.wechat.WechatPayAdapter;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 渠道装配：配置齐全 → 真实渠道；配置缺失 → 自动回落 mock，并明确告警（绝不静默假成功）。
 * 切换真实渠道只需要补环境变量，代码零改动。
 */
@Slf4j
@Component
public class ChannelRegistry {

    private final Map<Channel, ChannelRuntime> runtimes = new EnumMap<>(Channel.class);
    private final RilapayProperties properties;
    private final MockPlatform mockPlatform;
    private final MockLedger mockLedger;
    private final LocalServerAddress address;
    private final ChannelCircuitBreaker breaker;

    public ChannelRegistry(RilapayProperties properties, MockPlatform mockPlatform,
                           MockLedger mockLedger, LocalServerAddress address, ChannelCircuitBreaker breaker) {
        this.properties = properties;
        this.mockPlatform = mockPlatform;
        this.mockLedger = mockLedger;
        this.address = address;
        this.breaker = breaker;
        for (Channel channel : Channel.values()) {
            runtimes.put(channel, build(channel));
        }
    }

    private ChannelRuntime build(Channel channel) {
        List<String> missing = missingConfig(channel);
        boolean realReady = missing.isEmpty();
        String requestedMode = properties.getChannelMode() == null ? "auto" : properties.getChannelMode().trim();
        boolean forceMock = "mock".equalsIgnoreCase(requestedMode);
        boolean forceReal = "real".equalsIgnoreCase(requestedMode);

        if (forceReal && !realReady) {
            log.error("channel-mode=real 但 {} 商户参数不完整：{}。已回落 MOCK 渠道，不会产生真实资金。",
                    channel, missing);
        }

        if (realReady && !forceMock) {
            if (channel == Channel.WECHAT) {
                boolean publicKeyMode = notBlank(properties.getWechat().getPlatformPublicKeyPath())
                        && notBlank(properties.getWechat().getPlatformPublicKeyId());
                if (!publicKeyMode) {
                    log.warn("微信支付正在使用「平台证书自动下载」模式。2024-10 之后新开通的商户号不再下发平台证书，"
                            + "该模式会在初始化阶段下载证书失败并回落 MOCK。新商户请改用微信支付公钥模式："
                            + "设置 WECHAT_PLATFORM_PUBLIC_KEY_PATH + WECHAT_PLATFORM_PUBLIC_KEY_ID，"
                            + "并去掉 WECHAT_PLATFORM_CERTIFICATE_PATH。");
                }
            }
            try {
                PaymentChannelAdapter real = channel == Channel.WECHAT
                        ? new WechatPayAdapter(properties) : new AlipayAdapter(properties);
                ChannelMode actualMode = real.mode();
                log.info("渠道 {} 使用真实适配器（官方 SDK 直连），模式={}（{}）",
                        channel, actualMode, actualMode.label());
                String modeMessage = actualMode == ChannelMode.SANDBOX
                        ? "官方沙箱环境：接口与回调真实，资金虚拟，不进入对公账户" : null;
                return new ChannelRuntime(channel, actualMode, true, List.of(), modeMessage, guard(real));
            } catch (Exception e) {
                log.error("渠道 {} 真实适配器初始化失败，已回落 MOCK：{}", channel, e.getMessage());
                return new ChannelRuntime(channel, ChannelMode.MOCK, false, missing,
                        "真实渠道初始化失败，已回落 MOCK：" + e.getMessage(), guard(mock(channel)));
            }
        }

        String message = forceMock
                ? "channel-mode=mock，强制使用模拟渠道（不产生真实资金）"
                : "缺少商户参数：" + String.join(", ", missing) + "；当前使用 MOCK 渠道，不产生真实资金";
        return new ChannelRuntime(channel, ChannelMode.MOCK, false, missing, message, guard(mock(channel)));
    }

    /** 所有出站渠道调用统一经过熔断装饰器（入站回调不熔断）。 */
    private PaymentChannelAdapter guard(PaymentChannelAdapter adapter) {
        return new GuardedChannelAdapter(adapter, breaker);
    }

    private PaymentChannelAdapter mock(Channel channel) {
        return new MockChannelAdapter(channel, mockPlatform, mockLedger, address, properties);
    }

    public List<String> missingConfig(Channel channel) {
        List<String> missing = new ArrayList<>();
        if (channel == Channel.WECHAT) {
            RilapayProperties.Wechat cfg = properties.getWechat();
            require(missing, "WECHAT_MCH_ID", cfg.getMchId());
            require(missing, "WECHAT_API_V3_KEY(32位)", cfg.getApiV3Key());
            require(missing, "WECHAT_MERCHANT_SERIAL_NUMBER", cfg.getMerchantSerialNumber());
            requireFile(missing, "WECHAT_MERCHANT_PRIVATE_KEY_PATH", cfg.getMerchantPrivateKeyPath());
            boolean publicKeyMode = notBlank(cfg.getPlatformPublicKeyPath()) && notBlank(cfg.getPlatformPublicKeyId());
            boolean certificateMode = notBlank(cfg.getPlatformCertificatePath());
            if (!publicKeyMode && !certificateMode) {
                missing.add("WECHAT_PLATFORM_PUBLIC_KEY_PATH+WECHAT_PLATFORM_PUBLIC_KEY_ID 或 WECHAT_PLATFORM_CERTIFICATE_PATH");
            } else if (publicKeyMode) {
                requireFile(missing, "WECHAT_PLATFORM_PUBLIC_KEY_PATH", cfg.getPlatformPublicKeyPath());
            } else {
                requireFile(missing, "WECHAT_PLATFORM_CERTIFICATE_PATH", cfg.getPlatformCertificatePath());
            }
            require(missing, "WECHAT_NOTIFY_URL", cfg.getNotifyUrl());
            if (cfg.getAppIds().values().stream().noneMatch(this::notBlank)) {
                missing.add("WECHAT_APP_ID_APP/H5/JSAPI/MINI_PROGRAM/NATIVE(按场景)");
            }
        } else {
            RilapayProperties.Alipay cfg = properties.getAlipay();
            require(missing, "ALIPAY_APP_ID", cfg.getAppId());
            if (!notBlank(cfg.getAppPrivateKey())) {
                requireFile(missing, "ALIPAY_APP_PRIVATE_KEY_PATH", cfg.getAppPrivateKeyPath());
            }
            if (!notBlank(cfg.getAlipayPublicKey())) {
                requireFile(missing, "ALIPAY_PUBLIC_KEY_PATH", cfg.getAlipayPublicKeyPath());
            }
            require(missing, "ALIPAY_NOTIFY_URL", cfg.getNotifyUrl());
            require(missing, "ALIPAY_GATEWAY_URL", cfg.getGatewayUrl());
        }
        return missing;
    }

    private void require(List<String> missing, String name, String value) {
        if (!notBlank(value)) {
            missing.add(name);
        }
    }

    private void requireFile(List<String> missing, String name, String path) {
        if (!notBlank(path)) {
            missing.add(name);
            return;
        }
        if (!Files.exists(Path.of(path))) {
            missing.add(name + "(文件不存在)");
        }
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    public PaymentChannelAdapter adapter(Channel channel) {
        return runtimes.get(channel).adapter();
    }

    public ChannelRuntime runtime(Channel channel) {
        return runtimes.get(channel);
    }

    public List<ChannelRuntime> all() {
        return List.copyOf(runtimes.values());
    }

    public List<ChannelCapability> capabilities() {
        return runtimes.values().stream().map(r -> r.adapter().capability()).toList();
    }

    public ChannelMode modeOf(Channel channel) {
        return runtimes.get(channel).mode();
    }

    public java.util.Optional<MockChannelAdapter> mockAdapter(Channel channel) {
        PaymentChannelAdapter adapter = adapter(channel);
        if (adapter instanceof GuardedChannelAdapter guarded) {
            adapter = guarded.delegate();
        }
        return adapter instanceof MockChannelAdapter mock ? java.util.Optional.of(mock) : java.util.Optional.empty();
    }

    public String modeSummary() {
        return runtimes.values().stream()
                .map(r -> r.channel() + "=" + r.mode())
                .reduce((a, b) -> a + "," + b).orElse("");
    }

    public void logStartupSummary() {
        address.logStartupSummary(capabilities());
    }
}
