package com.graddu.rilapay.config;

import com.graddu.rilapay.channel.model.ChannelCapability;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 本机实际监听地址。mock 渠道的自回调必须走本机真实端口（测试环境端口随机）。
 */
@Slf4j
@Component
public class LocalServerAddress {

    private final RilapayProperties properties;
    private volatile int port = 8080;

    public LocalServerAddress(RilapayProperties properties) {
        this.properties = properties;
    }

    @EventListener
    public void onWebServerReady(WebServerInitializedEvent event) {
        this.port = event.getWebServer().getPort();
    }

    public String localBase() {
        return "http://127.0.0.1:" + port;
    }

    /** 给手机/扫码设备访问的地址：优先 RILAPAY_PUBLIC_BASE_URL，否则本机地址。 */
    public String publicBase() {
        String configured = properties.getPublicBaseUrl();
        if (configured != null && !configured.isBlank()) {
            return configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured;
        }
        return localBase();
    }

    public String notifyUrl(Channel channel) {
        return localBase() + "/v1/notify/" + channel.name().toLowerCase();
    }

    public void logStartupSummary(java.util.List<ChannelCapability> capabilities) {
        StringBuilder sb = new StringBuilder("\n================ Rilapay 渠道运行模式 ================\n");
        for (ChannelCapability cap : capabilities) {
            sb.append(String.format("  %-7s mode=%-4s available=%s reason=%s%n",
                    cap.channel(), cap.mode(), cap.available(),
                    cap.reasonMessage() == null ? "-" : cap.reasonMessage()));
        }
        sb.append("  对外地址: ").append(publicBase()).append('\n');
        sb.append("=====================================================");
        if (capabilities.stream().anyMatch(c -> c.mode().isSimulated())) {
            log.warn(sb.toString());
            if (capabilities.stream().anyMatch(c -> c.mode() == ChannelMode.SANDBOX)) {
                log.warn("存在沙箱渠道：接口真实但资金虚拟，不会进入对公账户。测完把 ALIPAY_SANDBOX 改回 false。");
            }
            if (capabilities.stream().anyMatch(c -> c.mode() == ChannelMode.MOCK)) {
                log.warn("存在 MOCK 渠道：不会产生真实资金。补齐商户参数后重启即可切换到真实渠道，代码无需改动。");
            }
        } else {
            log.info(sb.toString());
        }
    }
}
