package com.graddu.rilapay.api;

import com.graddu.rilapay.common.Ids;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.config.ChannelRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 注入 requestId / traceId，并在响应头回显当前渠道模式（MOCK/REAL），避免「静默假成功」。
 */
@Component("rilapayRequestContextFilter")
@Order(0)
public class RilapayRequestContextFilter extends OncePerRequestFilter {

    private final ChannelRegistry channelRegistry;

    public RilapayRequestContextFilter(ChannelRegistry channelRegistry) {
        this.channelRegistry = channelRegistry;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = request.getHeader("X-Request-Id");
        String traceId = request.getHeader("X-Trace-Id");
        if (requestId == null || requestId.isBlank()) {
            requestId = Ids.requestId();
        }
        if (traceId == null || traceId.isBlank()) {
            traceId = Ids.traceId();
        }
        RequestContext.set(requestId, traceId, channelRegistry.modeSummary());
        response.setHeader("X-Request-Id", requestId);
        response.setHeader("X-Trace-Id", traceId);
        response.setHeader("X-Channel-Mode", channelRegistry.modeSummary());
        try {
            chain.doFilter(request, response);
        } finally {
            RequestContext.clear();
        }
    }
}
