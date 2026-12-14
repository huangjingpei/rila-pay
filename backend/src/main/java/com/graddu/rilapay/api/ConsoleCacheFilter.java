package com.graddu.rilapay.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 控制台入口 index.html 禁止强缓存：重新发布后前端哈希资源名会变化，
 * 若浏览器缓存旧 index.html，会去请求已被替换掉的旧 JS 导致白屏。
 * 带哈希的 /console/assets/** 可以长期缓存，因此这里只处理入口页。
 */
@Component
@Order(1)
public class ConsoleCacheFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !(path.equals("/console") || path.equals("/console/") || path.equals("/console/index.html"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.setHeader("Pragma", "no-cache");
        chain.doFilter(request, response);
    }
}
