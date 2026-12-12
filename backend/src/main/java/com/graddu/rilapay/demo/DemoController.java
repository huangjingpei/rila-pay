package com.graddu.rilapay.demo;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.channel.mock.MockLedger;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.config.ChannelRuntime;
import com.graddu.rilapay.domain.entity.OutboxEvent;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.entity.RefundOrder;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.service.EventService;
import com.graddu.rilapay.domain.service.NotifyService;
import com.graddu.rilapay.domain.service.PaymentService;
import com.graddu.rilapay.domain.service.RefundService;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 演示/联调辅助接口：渠道模式、订单与事件观察、二维码生成。不属于 02 文档对外契约，前缀 /demo。
 */
@RestController
public class DemoController {

    private final ChannelRegistry channelRegistry;
    private final PaymentService paymentService;
    private final RefundService refundService;
    private final NotifyService notifyService;
    private final EventService eventService;
    private final EventSinkStore eventSinkStore;
    private final MockLedger mockLedger;

    public DemoController(ChannelRegistry channelRegistry, PaymentService paymentService, RefundService refundService,
                          NotifyService notifyService, EventService eventService, EventSinkStore eventSinkStore,
                          MockLedger mockLedger) {
        this.channelRegistry = channelRegistry;
        this.paymentService = paymentService;
        this.refundService = refundService;
        this.notifyService = notifyService;
        this.eventService = eventService;
        this.eventSinkStore = eventSinkStore;
        this.mockLedger = mockLedger;
    }

    @GetMapping("/demo/channel-status")
    public List<Dtos.ChannelStatusData> channelStatus() {
        List<Dtos.ChannelStatusData> list = new ArrayList<>();
        for (ChannelRuntime runtime : channelRegistry.all()) {
            list.add(new Dtos.ChannelStatusData(runtime.channel().name(), runtime.mode().name(),
                    runtime.adapter().capability().available(), runtime.missingConfig(), runtime.message()));
        }
        return list;
    }

    @GetMapping("/demo/orders")
    public List<Map<String, Object>> orders() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (PaymentOrder order : paymentService.recent()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("outTradeNo", order.getOutTradeNo());
            item.put("channel", order.getChannel().name());
            item.put("scene", order.getScene().name());
            item.put("status", order.getStatus().name());
            item.put("amount", order.getAmount());
            item.put("paidAmount", order.getPaidAmount());
            item.put("refundedAmount", order.getRefundedAmount());
            item.put("channelMode", order.getChannelMode() == null ? null : order.getChannelMode().name());
            item.put("channelTradeNo", order.getChannelTradeNo());
            item.put("createdAt", Times.iso(order.getCreatedAt()));
            item.put("paidAt", Times.iso(order.getPaidAt()));
            list.add(item);
        }
        return list;
    }

    @GetMapping("/demo/refunds")
    public List<Map<String, Object>> refunds() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (RefundOrder refund : refundService.recent()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("outRefundNo", refund.getOutRefundNo());
            item.put("outTradeNo", refund.getOutTradeNo());
            item.put("status", refund.getStatus().name());
            item.put("refundAmount", refund.getRefundAmount());
            item.put("attemptCount", refund.getAttemptCount());
            item.put("channelRefundNo", refund.getChannelRefundNo());
            item.put("createdAt", Times.iso(refund.getCreatedAt()));
            list.add(item);
        }
        return list;
    }

    @GetMapping("/demo/notifies")
    public List<Map<String, Object>> notifies() {
        List<Map<String, Object>> list = new ArrayList<>();
        notifyService.recent().forEach(record -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("channel", record.getChannel().name());
            item.put("eventId", record.getEventId());
            item.put("eventType", record.getEventType());
            item.put("verifyResult", record.getVerifyResult());
            item.put("processStatus", record.getProcessStatus());
            item.put("note", record.getNote());
            item.put("receivedAt", Times.iso(record.getReceivedAt()));
            list.add(item);
        });
        return list;
    }

    @GetMapping("/demo/events")
    public Map<String, Object> events() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sink", eventSinkStore.list());
        result.put("sinkStats", eventSinkStore.stats());
        List<Map<String, Object>> outbox = new ArrayList<>();
        for (OutboxEvent event : eventService.recent()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("eventId", event.getEventId());
            item.put("eventType", event.getEventType());
            item.put("outTradeNo", event.getOutTradeNo());
            item.put("sequence", event.getSequence());
            item.put("status", event.getStatus().name());
            item.put("attempts", event.getAttempts());
            item.put("lastError", event.getLastError());
            item.put("pushedAt", Times.iso(event.getPushedAt()));
            outbox.add(item);
        }
        result.put("outbox", outbox);
        return result;
    }

    @PostMapping("/demo/event-sink")
    public Map<String, Object> eventSink(HttpServletRequest request, @RequestBody(required = false) String body) {
        Map<String, String> headers = new LinkedHashMap<>();
        var names = request.getHeaderNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            headers.put(name, request.getHeader(name));
        }
        return eventSinkStore.accept(headers, body == null ? "" : body);
    }

    @GetMapping(value = "/api/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qr(@RequestParam String text,
                                     @RequestParam(defaultValue = "260") int size) throws Exception {
        QRCodeWriter writer = new QRCodeWriter();
        BitMatrix matrix = writer.encode(text, BarcodeFormat.QR_CODE, size, size);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(matrix, "PNG", out);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(out.toByteArray());
    }

    @DeleteMapping("/demo/mock-ledger")
    public ApiResponse<Map<String, Object>> clearLedger() {
        mockLedger.clear();
        return ApiResponse.ok(Map.of("cleared", true), null, RequestContext.requestId(), RequestContext.traceId());
    }

    @GetMapping("/demo/mock-ledger")
    public List<Map<String, Object>> ledger(@RequestParam Channel channel) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (MockLedger.Entry entry : mockLedger.all(channel)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("outTradeNo", entry.outTradeNo);
            item.put("scene", entry.scene);
            item.put("amount", entry.amount);
            item.put("refundedAmount", entry.refundedAmount);
            item.put("status", entry.status);
            item.put("channelTradeNo", entry.channelTradeNo);
            item.put("paidAt", Times.iso(entry.paidAt));
            list.add(item);
        }
        return list;
    }
}
