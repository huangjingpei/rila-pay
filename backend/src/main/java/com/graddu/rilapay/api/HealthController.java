package com.graddu.rilapay.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 无鉴权存活探针。
 *
 * <p>刻意放在 {@code /v1/} 前缀之外：{@link ApiSecurityFilter} 与 {@code RateLimitFilter}
 * 都只作用于 {@code /v1/**}，因此部署脚本、Nginx upstream 检查与外部监控可以用一条裸
 * {@code curl} 判活，而不必构造 {@code X-Timestamp} / {@code X-Nonce}。
 *
 * <p>不要用 {@code /v1/capabilities} 做存活判定：它要求秒级时间戳 + 一次性 nonce，
 * nonce 还会落库做唯一索引去重（{@code api_nonce_record}），高频探活会持续灌库，
 * 并且任何漏带请求头的探针都会拿到 401 而被误判成"服务未就绪"。
 *
 * <p>语义边界：本端点只表示「进程存活 + Web 层可服务」，不表示渠道可用。
 * 渠道是否走了真实资金，仍需读 {@code /v1/capabilities} 的 {@code mode}。
 */
@RestController
public class HealthController {

    @GetMapping({"/healthz", "/ping"})
    public Map<String, Object> healthz() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("ts", Instant.now().toString());
        return body;
    }
}
