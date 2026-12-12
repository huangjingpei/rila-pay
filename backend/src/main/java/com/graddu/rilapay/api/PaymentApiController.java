package com.graddu.rilapay.api;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.domain.service.PaymentService;
import com.graddu.rilapay.domain.view.Views;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/v1/payments")
public class PaymentApiController {

    private final PaymentService paymentService;

    public PaymentApiController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping
    public ApiResponse<Dtos.PaymentData> create(@RequestBody Dtos.CreatePaymentRequest request,
                                                @RequestHeader(value = "User-Agent", required = false) String userAgent) {
        Views.PaymentView view = paymentService.create(request, userAgent);
        return ApiResponse.ok(new Dtos.PaymentData(view), view.channel(),
                RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/{outTradeNo}")
    public ApiResponse<Dtos.QueryPaymentData> query(@PathVariable String outTradeNo,
                                                    @RequestParam(defaultValue = "false") boolean refresh,
                                                    @RequestHeader(value = "X-App-Id", required = false) String appId) {
        Dtos.QueryPaymentData data = paymentService.query(outTradeNo, refresh, appId);
        return ApiResponse.ok(data, data.payment().channel(), RequestContext.requestId(), RequestContext.traceId());
    }

    @PostMapping("/{outTradeNo}/close")
    public ApiResponse<Dtos.ClosePaymentData> close(@PathVariable String outTradeNo,
                                                    @RequestBody(required = false) Map<String, Object> body,
                                                    @RequestHeader(value = "X-App-Id", required = false) String appId) {
        String reason = body == null || body.get("reason") == null ? "USER_CANCEL" : String.valueOf(body.get("reason"));
        Dtos.ClosePaymentData data = paymentService.close(outTradeNo, reason, appId);
        return ApiResponse.ok(data, data.payment().channel(), RequestContext.requestId(), RequestContext.traceId());
    }

    @PostMapping("/{outTradeNo}/sync")
    public ApiResponse<Dtos.SyncPaymentData> sync(@PathVariable String outTradeNo,
                                                  @RequestHeader(value = "X-App-Id", required = false) String appId) {
        Dtos.SyncPaymentData data = paymentService.sync(outTradeNo, appId);
        return ApiResponse.ok(data, data.payment().channel(), RequestContext.requestId(), RequestContext.traceId());
    }
}
