package com.graddu.rilapay.api;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.DiffType;
import com.graddu.rilapay.domain.enums.HandleStatus;
import com.graddu.rilapay.domain.service.ReconService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
public class ReconApiController {

    private final ReconService reconService;

    public ReconApiController(ReconService reconService) {
        this.reconService = reconService;
    }

    @PostMapping("/v1/recons")
    public ApiResponse<Dtos.ReconTaskData> create(@RequestBody Dtos.ReconCreateRequest request) {
        Dtos.ReconTaskData data = reconService.create(request);
        return ApiResponse.ok(data, data.channel(), RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/v1/recons/diffs")
    public ApiResponse<Dtos.PageData<Dtos.DiffData>> diffs(
            @RequestParam String billDate,
            @RequestParam(required = false) Channel channel,
            @RequestParam(required = false) DiffType diffType,
            @RequestParam(required = false) HandleStatus handleStatus,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "50") int pageSize) {
        Dtos.PageData<Dtos.DiffData> data = reconService.diffs(billDate, channel, diffType, handleStatus, pageNo, pageSize);
        return ApiResponse.ok(data, channel, RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/v1/recons/{taskId}")
    public ApiResponse<Dtos.ReconTaskData> get(@PathVariable String taskId) {
        Dtos.ReconTaskData data = reconService.get(taskId);
        return ApiResponse.ok(data, data.channel(), RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/v1/statements/{billDate}")
    public ApiResponse<Dtos.StatementData> statement(@PathVariable String billDate,
                                                     @RequestParam Channel channel,
                                                     @RequestParam(defaultValue = "TRADE") BillType billType) {
        Dtos.StatementData data = reconService.statement(billDate, channel, billType);
        return ApiResponse.ok(data, channel, RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/v1/statements/{billDate}/download")
    public ResponseEntity<byte[]> download(@PathVariable String billDate,
                                           @RequestParam Channel channel,
                                           @RequestParam(defaultValue = "TRADE") BillType billType) {
        byte[] content = reconService.readStatement(billDate, channel, billType);
        String fileName = channel.name().toLowerCase() + "-" + billDate + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(content);
    }
}
