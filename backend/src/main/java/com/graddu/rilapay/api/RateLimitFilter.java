package com.graddu.rilapay.api;

import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.ClientIp;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.common.QpsLimiter;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.config.RilapayProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 限流（02 §2.0「单用户 5 QPS、单 IP 30 QPS」）：超限返回 429 + {@code 40003} + {@code Retry-After}。
 * 只作用于对外 /v1 接口；平台回调（/v1/notify）与运维读接口（/v1/ops）不在此限流。
 */
@Component
@Order(2)
public class RateLimitFilter extends OncePerRequestFilter {

    private final RilapayProperties properties;
    private final QpsLimiter ipLimiter;
    private final QpsLimiter userLimiter;
    private volatile long lastEvictAt = 0L;

    public RateLimitFilter(RilapayProperties properties) {
        this.properties = properties;
        this.ipLimiter = new QpsLimiter(properties.getLimit().getIpQps());
        this.userLimiter = new QpsLimiter(properties.getLimit().getUserQps());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith("/v1/") || path.startsWith("/v1/notify/") || path.startsWith("/v1/ops/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        evictIfNeeded();
        if (!properties.getLimit().isEnabled()) {
            chain.doFilter(request, response);
            return;
        }
        String ip = ClientIp.resolve(request);
        if (!ipLimiter.tryAcquire(ip)) {
            reject(response, "单 IP 请求过于频繁，请稍后重试");
            return;
        }
        boolean write = !"GET".equalsIgnoreCase(request.getMethod());
        if (write) {
            String caller = request.getHeader("X-App-Id");
            String userKey = caller == null || caller.isBlank() ? ip : caller.trim();
            if (!userLimiter.tryAcquire(userKey)) {
                reject(response, "请求过于频繁，请稍后重试");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, String message) throws IOException {
        Metrics.inc(Metrics.RATE_LIMITED);
        response.setStatus(ApiCode.RATE_LIMITED.httpStatus());
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Retry-After", String.valueOf(Math.max(1, properties.getLimit().getRetryAfterSeconds())));
        response.getWriter().write(Json.toJson(ApiResponse.fail(ApiCode.RATE_LIMITED, message, null,
                RequestContext.requestId(), RequestContext.traceId(), null)));
    }

    private void evictIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - lastEvictAt > 5000L) {
            lastEvictAt = now;
            ipLimiter.evictStale();
            userLimiter.evictStale();
        }
    }
}
