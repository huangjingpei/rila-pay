package com.graddu.rilapay.api;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.domain.service.AlertService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * 运维只读接口：告警出口与指标快照。
 * 这是 02 文档之外的**新增**读接口（不改任何既有字段），用于替代 actuator：一期不引依赖，
 * 但「告警必须可查、指标必须可采」的要求不能只靠日志（03 §4.2 P1-11）。
 */
@RestController
@RequestMapping("/v1/ops")
public class OpsApiController {

    private final AlertService alertService;

    public OpsApiController(AlertService alertService) {
        this.alertService = alertService;
    }

    @GetMapping("/alerts")
    public ApiResponse<List<Dtos.AlertData>> alerts(@RequestParam(defaultValue = "50") int limit) {
        int safe = Math.min(200, Math.max(1, limit));
        List<Dtos.AlertData> data = alertService.recent(safe).stream()
                .map(a -> new Dtos.AlertData(a.getAlertId(), a.getAlertType(), a.getSeverity(),
                        a.getOutTradeNo(), a.getSummary(), Times.iso(a.getCreatedAt())))
                .toList();
        return ApiResponse.ok(data, null, RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/metrics")
    public ApiResponse<Dtos.MetricsData> metrics() {
        Dtos.MetricsData data = new Dtos.MetricsData(Metrics.snapshot(), Times.iso(Instant.now()));
        return ApiResponse.ok(data, null, RequestContext.requestId(), RequestContext.traceId());
    }
}
