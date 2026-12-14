package com.graddu.rilapay.api;

import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.config.RilapayProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Vue3 管理控制台鉴权：{@code /api/console/**} 必须携带 {@code X-Console-Token}。
 *
 * <p>放在 {@code /v1/**} 之外，与商户 API 的签名/时间戳/nonce 体系隔离：
 * 控制台是运维操作面，令牌只保存在服务端环境变量 {@code CONSOLE_ADMIN_TOKEN}，
 * 未配置时直接拒绝（fail-closed），不会退化成无鉴权接口。</p>
 */
@Component
@Order(0)
public class ConsoleAuthFilter extends OncePerRequestFilter {

    private static final String HEADER = "X-Console-Token";

    private final RilapayProperties properties;

    public ConsoleAuthFilter(RilapayProperties properties) {
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/console/")) {
            return true;
        }
        // 二维码图片接口返回 image/png，<img src> 无法带请求头，允许用 query 参数传令牌
        return path.equals("/api/console/qr.png");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String configured = properties.getConsole() == null ? null : properties.getConsole().getAdminToken();
        if (configured == null || configured.isBlank()) {
            reject(response, 503, "控制台未启用：服务端未配置 CONSOLE_ADMIN_TOKEN");
            return;
        }
        String token = request.getHeader(HEADER);
        if (token == null || token.isBlank()) {
            reject(response, 401, "缺少 " + HEADER + " 请求头，请先在控制台登录");
            return;
        }
        boolean match = MessageDigest.isEqual(
                token.trim().getBytes(StandardCharsets.UTF_8),
                configured.trim().getBytes(StandardCharsets.UTF_8));
        if (!match) {
            reject(response, 401, "控制台访问令牌无效");
            return;
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("code", status == 503 ? "50002" : "40001");
        body.put("message", message);
        body.put("data", null);
        response.getWriter().write(Json.toJson(body));
    }
}
