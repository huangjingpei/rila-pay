package com.graddu.rilapay.api;

import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.service.AlertService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 平台回调入口的安全守卫（01 §2.7 第 6 条「仅接受平台来源」）。
 *
 * <p>验签：所有适配器（含 MOCK）在 {@code parseNotify} 内**无条件**验签，验签失败抛 30002，
 * 不存在「配置开关关掉验签」的路径，因此这里只补来源 IP 维度。</p>
 *
 * <p>白名单：未配置时**不静默放行** —— 启动与首次回调都会写 WARN 告警（落 alert_record）。
 * 之所以不直接拒绝：mock/本地联调没有固定出口 IP，硬拒绝会让回调链路整体不可用；
 * 生产环境应在 08 环境清单里把 {@code RILAPAY_NOTIFY_IP_WHITELIST} 配全。</p>
 */
@Slf4j
@Component
public class CallbackGuard {

    public static final String ALERT_TYPE_MISSING = "NOTIFY_IP_WHITELIST_MISSING";
    public static final String ALERT_TYPE_REJECTED = "NOTIFY_IP_REJECTED";

    private final RilapayProperties properties;
    private final AlertService alertService;

    public CallbackGuard(RilapayProperties properties, AlertService alertService) {
        this.properties = properties;
        this.alertService = alertService;
    }

    public void verifySource(HttpServletRequest request, String channel) {
        verifySource(com.graddu.rilapay.common.ClientIp.resolve(request), channel);
    }

    public void verifySource(String ip, String channel) {
        List<String> whitelist = effectiveWhitelist();
        if (whitelist.isEmpty()) {
            alertService.alertOnce(ALERT_TYPE_MISSING, ALERT_TYPE_MISSING, AlertService.WARN,
                    "未配置回调来源 IP 白名单（rilapay.security.notify-ip-whitelist），已按验签结果放行",
                    AlertService.detail("channel", channel, "ip", ip));
            return;
        }
        if (!matches(whitelist, ip)) {
            Metrics.inc(Metrics.NOTIFY_REJECTED);
            alertService.alert(ALERT_TYPE_REJECTED, AlertService.ERROR, null,
                    "回调来源 IP 不在白名单，已拒绝",
                    AlertService.detail("channel", channel, "ip", ip, "whitelist", String.join(",", whitelist)));
            throw new ApiException(ApiCode.UNAUTHORIZED, "回调来源 IP 不在白名单: " + ip);
        }
    }

    /** 过滤空串：环境变量写成空值时不能变成「一条空规则 → 全部拒绝」。 */
    public List<String> effectiveWhitelist() {
        List<String> configured = properties.getSecurity().getNotifyIpWhitelist();
        if (configured == null) {
            return List.of();
        }
        return configured.stream().filter(entry -> entry != null && !entry.isBlank()).toList();
    }

    /** 支持精确 IP 与 IPv4 CIDR（如 {@code 203.0.113.0/24}）。 */
    public static boolean matches(List<String> whitelist, String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        for (String entry : whitelist) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String rule = entry.trim();
            if (rule.contains("/")) {
                if (cidrMatches(rule, ip.trim())) {
                    return true;
                }
            } else if (rule.equalsIgnoreCase(ip.trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean cidrMatches(String rule, String ip) {
        String[] parts = rule.split("/", 2);
        try {
            byte[] network = ipv4(parts[0].trim());
            byte[] address = ipv4(ip);
            if (network == null || address == null) {
                return false;
            }
            int prefix = Integer.parseInt(parts[1].trim());
            if (prefix < 0 || prefix > 32) {
                return false;
            }
            int fullBytes = prefix / 8;
            int remainBits = prefix % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (network[i] != address[i]) {
                    return false;
                }
            }
            if (remainBits == 0) {
                return true;
            }
            int mask = 0xFF << (8 - remainBits) & 0xFF;
            return (network[fullBytes] & mask) == (address[fullBytes] & mask);
        } catch (Exception e) {
            log.warn("回调 IP 白名单规则非法，已忽略: {}", rule);
            return false;
        }
    }

    private static byte[] ipv4(String value) {
        if (value == null) {
            return null;
        }
        String[] octets = value.trim().split("\\.");
        if (octets.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int octet = Integer.parseInt(octets[i]);
            if (octet < 0 || octet > 255) {
                return null;
            }
            bytes[i] = (byte) octet;
        }
        return bytes;
    }
}
