package com.graddu.rilapay.common;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 真实来源 IP 解析。
 * 注意：{@code X-Forwarded-For} 只有在网关/反向代理可信（{@code server.forward-headers-strategy}）时才有意义，
 * 直连公网时必须依赖容器拿到的 remoteAddr，否则该头可被伪造。
 */
public final class ClientIp {

    private ClientIp() {
    }

    public static String resolve(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
