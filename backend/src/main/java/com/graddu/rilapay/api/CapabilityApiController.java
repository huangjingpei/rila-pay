package com.graddu.rilapay.api;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.Scene;
import com.graddu.rilapay.domain.service.CapabilityService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CapabilityApiController {

    private final CapabilityService capabilityService;

    public CapabilityApiController(CapabilityService capabilityService) {
        this.capabilityService = capabilityService;
    }

    @GetMapping("/v1/capabilities")
    public ApiResponse<Dtos.CapabilityData> capabilities(@RequestParam(required = false) Channel channel,
                                                         @RequestParam(required = false) Scene scene) {
        Dtos.CapabilityData data = capabilityService.query(channel, scene);
        return ApiResponse.ok(data, channel, RequestContext.requestId(), RequestContext.traceId());
    }
}
