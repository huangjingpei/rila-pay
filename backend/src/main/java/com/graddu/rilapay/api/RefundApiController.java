package com.graddu.rilapay.api;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.domain.service.RefundService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/refunds")
public class RefundApiController {

    private final RefundService refundService;

    public RefundApiController(RefundService refundService) {
        this.refundService = refundService;
    }

    @PostMapping
    public ApiResponse<Dtos.RefundData> create(@RequestBody Dtos.CreateRefundRequest request,
                                              @RequestHeader(value = "X-App-Id", required = false) String appId) {
        Dtos.RefundData data = refundService.create(request, appId);
        return ApiResponse.ok(data, data.refund().channel(), RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/{outRefundNo}")
    public ApiResponse<Dtos.RefundQueryData> query(@PathVariable String outRefundNo,
                                                   @RequestParam(defaultValue = "false") boolean refresh,
                                                   @RequestHeader(value = "X-App-Id", required = false) String appId) {
        Dtos.RefundQueryData data = refundService.query(outRefundNo, refresh, appId);
        return ApiResponse.ok(data, data.refund().channel(), RequestContext.requestId(), RequestContext.traceId());
    }

    @PostMapping("/{outRefundNo}/retry")
    public ApiResponse<Dtos.RetryRefundData> retry(@PathVariable String outRefundNo,
                                                   @RequestHeader(value = "X-App-Id", required = false) String appId) {
        Dtos.RetryRefundData data = refundService.retry(outRefundNo, appId);
        return ApiResponse.ok(data, data.refund().channel(), RequestContext.requestId(), RequestContext.traceId());
    }
}
