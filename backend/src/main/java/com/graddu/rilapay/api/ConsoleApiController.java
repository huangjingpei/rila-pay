package com.graddu.rilapay.api;

import com.google.gson.reflect.TypeToken;
import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.channel.model.ChannelCapability;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.ApiResponse;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.common.RequestContext;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.config.ChannelRuntime;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.demo.MockCashierController;
import com.graddu.rilapay.domain.entity.AlertRecord;
import com.graddu.rilapay.domain.entity.NotifyEventRecord;
import com.graddu.rilapay.domain.entity.OutboxEvent;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.entity.ReconTask;
import com.graddu.rilapay.domain.entity.RefundOrder;
import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.enums.Scene;
import com.graddu.rilapay.domain.repository.NotifyEventRecordRepository;
import com.graddu.rilapay.domain.repository.OutboxEventRepository;
import com.graddu.rilapay.domain.repository.PaymentOrderRepository;
import com.graddu.rilapay.domain.repository.RefundOrderRepository;
import com.graddu.rilapay.domain.service.AlertService;
import com.graddu.rilapay.domain.service.CapabilityService;
import com.graddu.rilapay.domain.service.PaymentService;
import com.graddu.rilapay.domain.service.ReconService;
import com.graddu.rilapay.domain.service.RefundService;
import com.graddu.rilapay.domain.view.Views;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Vue3 管理控制台 API（{@code /api/console/**}，由 {@link ConsoleAuthFilter} 校验 X-Console-Token）。
 *
 * <p>覆盖：总览/资金汇总、订单查询与详情、测试下单/批量下单、查单刷新/强制同步/关单、
 * 退款创建/查询/重试、对账任务/差异/账单下载、回调与事件流水、告警与指标，
 * 以及 MOCK 渠道的模拟收银台动作（真实/沙箱渠道会被拒绝，不会伪造支付成功）。</p>
 */
@RestController
@RequestMapping("/api/console")
public class ConsoleApiController {

    private final PaymentService paymentService;
    private final RefundService refundService;
    private final ReconService reconService;
    private final CapabilityService capabilityService;
    private final AlertService alertService;
    private final ChannelRegistry channelRegistry;
    private final RilapayProperties properties;
    private final PaymentOrderRepository paymentRepository;
    private final RefundOrderRepository refundRepository;
    private final OutboxEventRepository outboxRepository;
    private final NotifyEventRecordRepository notifyRepository;
    private final MockCashierController mockCashierController;

    public ConsoleApiController(PaymentService paymentService, RefundService refundService,
                                ReconService reconService, CapabilityService capabilityService,
                                AlertService alertService, ChannelRegistry channelRegistry,
                                RilapayProperties properties, PaymentOrderRepository paymentRepository,
                                RefundOrderRepository refundRepository, OutboxEventRepository outboxRepository,
                                NotifyEventRecordRepository notifyRepository,
                                MockCashierController mockCashierController) {
        this.paymentService = paymentService;
        this.refundService = refundService;
        this.reconService = reconService;
        this.capabilityService = capabilityService;
        this.alertService = alertService;
        this.channelRegistry = channelRegistry;
        this.properties = properties;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.outboxRepository = outboxRepository;
        this.notifyRepository = notifyRepository;
        this.mockCashierController = mockCashierController;
    }

    // ------------------------------------------------------------------ 会话 / 总览
    @GetMapping("/session")
    public ApiResponse<Map<String, Object>> session() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("serverTime", Times.iso(Instant.now()));
        data.put("publicBaseUrl", properties.getPublicBaseUrl());
        data.put("channelSummary", channelRegistry.modeSummary());
        data.put("channelMode", properties.getChannelMode());
        return ok(data);
    }

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview() {
        List<PaymentOrder> orders = paymentRepository.findAll();
        List<RefundOrder> refunds = refundRepository.findAll();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("serverTime", Times.iso(Instant.now()));
        data.put("channelSummary", channelRegistry.modeSummary());
        data.put("funds", computeFunds(orders, refunds));
        data.put("channels", channelRuntimes());
        data.put("capabilities", capabilityService.query(null, null));
        data.put("recentOrders", orders.stream()
                .sorted(Comparator.comparing(PaymentOrder::getCreatedAt).reversed())
                .limit(8).map(this::orderMap).toList());
        data.put("recentRefunds", refunds.stream()
                .sorted(Comparator.comparing(RefundOrder::getCreatedAt).reversed())
                .limit(8).map(r -> refundMap(r, null)).toList());
        data.put("alerts", alertService.recent(12).stream().map(this::alertMap).toList());
        data.put("counters", Metrics.snapshot());
        return ok(data);
    }

    @GetMapping("/capabilities")
    public ApiResponse<Dtos.CapabilityData> capabilities(@RequestParam(required = false) String channel,
                                                         @RequestParam(required = false) String scene) {
        return ok(capabilityService.query(enumOrNull(Channel.class, channel), enumOrNull(Scene.class, scene)));
    }

    @GetMapping("/metrics")
    public ApiResponse<Map<String, Object>> metrics() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("counters", Metrics.snapshot());
        data.put("collectedAt", Times.iso(Instant.now()));
        return ok(data);
    }

    @GetMapping("/alerts")
    public ApiResponse<List<Map<String, Object>>> alerts(@RequestParam(defaultValue = "100") int limit) {
        int safe = Math.min(200, Math.max(1, limit));
        return ok(alertService.recent(safe).stream().map(this::alertMap).toList());
    }

    // ------------------------------------------------------------------ 订单
    @GetMapping("/orders")
    public ApiResponse<Map<String, Object>> orders(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String mode,
            @RequestParam(required = false) String scene,
            @RequestParam(required = false) String dateFrom,
            @RequestParam(required = false) String dateTo,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        Channel ch = enumOrNull(Channel.class, channel);
        boolean pendingAlias = "PENDING".equalsIgnoreCase(status == null ? "" : status.trim());
        PaymentStatus st = pendingAlias ? null : enumOrNull(PaymentStatus.class, status);
        ChannelMode md = enumOrNull(ChannelMode.class, mode);
        Scene sc = enumOrNull(Scene.class, scene);
        Instant from = parseDateStart(dateFrom);
        Instant to = parseDateEnd(dateTo);

        Specification<PaymentOrder> spec = (root, query, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            if (keyword != null && !keyword.isBlank()) {
                String like = "%" + keyword.trim().toLowerCase() + "%";
                ps.add(cb.or(
                        cb.like(cb.lower(root.get("outTradeNo")), like),
                        cb.like(cb.lower(root.get("subject")), like),
                        cb.like(cb.lower(root.get("channelTradeNo")), like)));
            }
            if (ch != null) {
                ps.add(cb.equal(root.get("channel"), ch));
            }
            if (pendingAlias) {
                ps.add(root.get("status").in(PaymentStatus.INIT, PaymentStatus.PAYING));
            } else if (st != null) {
                ps.add(cb.equal(root.get("status"), st));
            }
            if (md != null) {
                ps.add(cb.equal(root.get("channelMode"), md));
            }
            if (sc != null) {
                ps.add(cb.equal(root.get("scene"), sc));
            }
            if (from != null) {
                ps.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                ps.add(cb.lessThanOrEqualTo(root.get("createdAt"), to));
            }
            return ps.isEmpty() ? cb.conjunction() : cb.and(ps.toArray(new Predicate[0]));
        };
        int safePage = Math.max(1, pageNo);
        int safeSize = Math.min(100, Math.max(1, pageSize));
        Page<PaymentOrder> page = paymentRepository.findAll(spec,
                PageRequest.of(safePage - 1, safeSize,
                        Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", page.getContent().stream().map(this::orderMap).toList());
        data.put("pageNo", safePage);
        data.put("pageSize", safeSize);
        data.put("total", page.getTotalElements());
        data.put("hasNext", page.hasNext());
        return ok(data);
    }

    @GetMapping("/orders/{outTradeNo}")
    public ApiResponse<Map<String, Object>> orderDetail(@PathVariable String outTradeNo) {
        PaymentOrder order = paymentService.requireOrder(outTradeNo);
        List<RefundOrder> refunds = refundRepository.findByOutTradeNo(outTradeNo).stream()
                .sorted(Comparator.comparing(RefundOrder::getCreatedAt).reversed()).toList();
        List<OutboxEvent> events = outboxRepository.findByOutTradeNoOrderByOccurredAtDesc(outTradeNo);
        List<Map<String, Object>> alerts = alertService.recent(200).stream()
                .filter(a -> outTradeNo.equals(a.getOutTradeNo()))
                .map(this::alertMap).toList();
        List<Map<String, Object>> notifies = notifyRepository.findTop100ByOrderByReceivedAtDesc().stream()
                .filter(n -> (n.getRawBody() != null && n.getRawBody().contains(outTradeNo))
                        || (order.getChannelTradeNo() != null && n.getRawBody() != null
                        && n.getRawBody().contains(order.getChannelTradeNo())))
                .map(this::notifyMap).toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order", orderMap(order));
        data.put("refunds", refunds.stream().map(r -> refundMap(r, order)).toList());
        data.put("events", events.stream().map(this::outboxMap).toList());
        data.put("notifies", notifies);
        data.put("alerts", alerts);
        return ok(data);
    }

    @PostMapping("/orders")
    public ApiResponse<Map<String, Object>> createOrder(@RequestBody Map<String, Object> body) {
        PaymentOrder created = doCreateOrder(body, null);
        PaymentOrder order = paymentService.requireOrder(created.getOutTradeNo());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order", orderMap(order));
        data.put("payment", com.graddu.rilapay.domain.view.PayViews.of(order));
        return ok(data, order.getChannel());
    }

    @PostMapping("/orders/batch")
    public ApiResponse<Map<String, Object>> createBatch(@RequestBody Map<String, Object> body) {
        int count = (int) Math.min(20, Math.max(1, longVal(body, "count", 3)));
        Channel channel = enumOrNull(Channel.class, str(body, "channel"));
        if (channel == null) {
            channel = Channel.ALIPAY;
        }
        List<Map<String, Object>> items = new ArrayList<>();
        int ok = 0;
        int failed = 0;
        for (int i = 0; i < count; i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            try {
                Map<String, Object> one = new LinkedHashMap<>(body);
                one.remove("count");
                String prefix = str(body, "subjectPrefix");
                if (prefix == null || prefix.isBlank()) {
                    prefix = "Rilapay 联调商品";
                }
                one.put("subject", prefix + " #" + (i + 1));
                one.put("outTradeNo", "");
                PaymentOrder created = doCreateOrder(one, null);
                PaymentOrder order = paymentService.requireOrder(created.getOutTradeNo());
                item.put("success", true);
                item.put("order", orderMap(order));
                ok++;
            } catch (Exception e) {
                item.put("success", false);
                item.put("message", e.getMessage());
                failed++;
            }
            items.add(item);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", count);
        data.put("successCount", ok);
        data.put("failedCount", failed);
        data.put("items", items);
        return ok(data, channel);
    }

    @PostMapping("/orders/{outTradeNo}/query")
    public ApiResponse<Dtos.QueryPaymentData> queryOrder(@PathVariable String outTradeNo,
                                                         @RequestParam(defaultValue = "true") boolean refresh) {
        Dtos.QueryPaymentData data = paymentService.query(outTradeNo, refresh, null);
        return ok(data, data.payment().channel());
    }

    @PostMapping("/orders/{outTradeNo}/sync")
    public ApiResponse<Dtos.SyncPaymentData> syncOrder(@PathVariable String outTradeNo) {
        Dtos.SyncPaymentData data = paymentService.sync(outTradeNo, null);
        return ok(data, data.payment().channel());
    }

    @PostMapping("/orders/{outTradeNo}/close")
    public ApiResponse<Dtos.ClosePaymentData> closeOrder(@PathVariable String outTradeNo,
                                                         @RequestBody(required = false) Map<String, Object> body) {
        String reason = str(body, "reason");
        if (reason == null || reason.isBlank()) {
            reason = "CONSOLE_CLOSE";
        }
        Dtos.ClosePaymentData data = paymentService.close(outTradeNo, reason, null);
        return ok(data, data.payment().channel());
    }

    // ------------------------------------------------------------------ 退款
    @GetMapping("/refunds")
    public ApiResponse<Map<String, Object>> refunds(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String dateFrom,
            @RequestParam(required = false) String dateTo,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        Channel ch = enumOrNull(Channel.class, channel);
        RefundStatus st = enumOrNull(RefundStatus.class, status);
        Instant from = parseDateStart(dateFrom);
        Instant to = parseDateEnd(dateTo);
        Specification<RefundOrder> spec = (root, query, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            if (keyword != null && !keyword.isBlank()) {
                String like = "%" + keyword.trim().toLowerCase() + "%";
                ps.add(cb.or(
                        cb.like(cb.lower(root.get("outRefundNo")), like),
                        cb.like(cb.lower(root.get("outTradeNo")), like),
                        cb.like(cb.lower(root.get("channelRefundNo")), like)));
            }
            if (ch != null) {
                ps.add(cb.equal(root.get("channel"), ch));
            }
            if (st != null) {
                ps.add(cb.equal(root.get("status"), st));
            }
            if (from != null) {
                ps.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                ps.add(cb.lessThanOrEqualTo(root.get("createdAt"), to));
            }
            return ps.isEmpty() ? cb.conjunction() : cb.and(ps.toArray(new Predicate[0]));
        };
        int safePage = Math.max(1, pageNo);
        int safeSize = Math.min(100, Math.max(1, pageSize));
        Page<RefundOrder> page = refundRepository.findAll(spec,
                PageRequest.of(safePage - 1, safeSize,
                        Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        Map<String, PaymentOrder> orderCache = new LinkedHashMap<>();
        List<Map<String, Object>> list = page.getContent().stream().map(r -> {
            PaymentOrder o = orderCache.computeIfAbsent(r.getOutTradeNo(),
                    no -> paymentRepository.findByOutTradeNo(no).orElse(null));
            return refundMap(r, o);
        }).toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", list);
        data.put("pageNo", safePage);
        data.put("pageSize", safeSize);
        data.put("total", page.getTotalElements());
        data.put("hasNext", page.hasNext());
        return ok(data);
    }

    @PostMapping("/refunds")
    public ApiResponse<Map<String, Object>> createRefund(@RequestBody Map<String, Object> body) {
        String outTradeNo = str(body, "outTradeNo");
        if (outTradeNo == null || outTradeNo.isBlank()) {
            throw new ApiException(ApiCode.PARAM_INVALID, "outTradeNo 必填");
        }
        long refundAmount = longVal(body, "refundAmount", 0);
        String reason = str(body, "reason");
        if (reason == null || reason.isBlank()) {
            reason = "控制台退款";
        }
        String outRefundNo = str(body, "outRefundNo");
        if (outRefundNo == null || outRefundNo.isBlank()) {
            outRefundNo = generateNo("RF");
        }
        Dtos.RefundData created = refundService.create(new Dtos.CreateRefundRequest(
                outRefundNo, outTradeNo, refundAmount, null, reason, null), null);
        RefundOrder refund = refundRepository.findByOutRefundNo(outRefundNo)
                .orElseThrow(() -> new ApiException(ApiCode.SYSTEM_ERROR, "退款单落库后回读失败"));
        PaymentOrder order = paymentService.requireOrder(outTradeNo);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("refund", refundMap(refund, order));
        data.put("order", orderMap(order));
        data.put("view", created.refund());
        return ok(data, refund.getChannel());
    }

    @PostMapping("/refunds/{outRefundNo}/query")
    public ApiResponse<Dtos.RefundQueryData> queryRefund(@PathVariable String outRefundNo,
                                                         @RequestParam(defaultValue = "true") boolean refresh) {
        Dtos.RefundQueryData data = refundService.query(outRefundNo, refresh, null);
        return ok(data, data.refund().channel());
    }

    @PostMapping("/refunds/{outRefundNo}/retry")
    public ApiResponse<Dtos.RetryRefundData> retryRefund(@PathVariable String outRefundNo) {
        Dtos.RetryRefundData data = refundService.retry(outRefundNo, null);
        return ok(data, data.refund().channel());
    }

    // ------------------------------------------------------------------ 对账 / 账单
    @GetMapping("/recons")
    public ApiResponse<Map<String, Object>> recons(@RequestParam(required = false) String billDate) {
        LocalDate date = null;
        if (billDate != null && !billDate.isBlank()) {
            try {
                date = LocalDate.parse(billDate.trim());
            } catch (Exception e) {
                throw new ApiException(ApiCode.PARAM_INVALID, "billDate 格式必须为 yyyy-MM-dd");
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tasks", reconService.list(date));
        return ok(data);
    }

    @PostMapping("/recons")
    public ApiResponse<Dtos.ReconTaskData> createRecon(@RequestBody Map<String, Object> body) {
        Channel channel = enumOrNull(Channel.class, str(body, "channel"));
        Dtos.ReconTaskData data = reconService.create(new Dtos.ReconCreateRequest(
                str(body, "billDate"), channel, enumOrNull(BillType.class, str(body, "billType")),
                boolVal(body, "force")));
        return ok(data, data.channel());
    }

    @GetMapping("/recons/{taskId}")
    public ApiResponse<Map<String, Object>> reconDetail(@PathVariable String taskId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("task", reconService.get(taskId));
        data.put("diffs", reconService.diffsByTask(taskId));
        return ok(data);
    }

    @GetMapping("/statements")
    public ApiResponse<Dtos.StatementData> statement(@RequestParam String billDate,
                                                     @RequestParam String channel,
                                                     @RequestParam(defaultValue = "TRADE") String billType) {
        Channel ch = enumReq(Channel.class, channel, "channel");
        BillType bt = enumReq(BillType.class, billType, "billType");
        return ok(reconService.statement(billDate, ch, bt), ch);
    }

    @GetMapping("/statements/{billDate}/download")
    public ResponseEntity<byte[]> downloadStatement(@PathVariable String billDate,
                                                    @RequestParam String channel,
                                                    @RequestParam(defaultValue = "TRADE") String billType) {
        Channel ch = enumReq(Channel.class, channel, "channel");
        BillType bt = enumReq(BillType.class, billType, "billType");
        byte[] content = reconService.readStatement(billDate, ch, bt);
        String fileName = ch.name().toLowerCase() + "-" + billDate + "-" + bt.name().toLowerCase() + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(content);
    }

    // ------------------------------------------------------------------ 资金流水
    @GetMapping("/ledger")
    public ApiResponse<Map<String, Object>> ledger(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String mode,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String dateFrom,
            @RequestParam(required = false) String dateTo,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "30") int pageSize) {
        Channel ch = enumOrNull(Channel.class, channel);
        ChannelMode md = enumOrNull(ChannelMode.class, mode);
        Instant from = parseDateStart(dateFrom);
        Instant to = parseDateEnd(dateTo);
        List<Map<String, Object>> all = buildLedger(keyword, ch, md, type, from, to);
        int safeSize = Math.min(200, Math.max(1, pageSize));
        int safePage = Math.max(1, pageNo);
        int fromIdx = Math.min((safePage - 1) * safeSize, all.size());
        int toIdx = Math.min(fromIdx + safeSize, all.size());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", all.subList(fromIdx, toIdx));
        data.put("pageNo", safePage);
        data.put("pageSize", safeSize);
        data.put("total", all.size());
        data.put("hasNext", toIdx < all.size());
        long inSum = all.stream().filter(e -> "IN".equals(e.get("direction")))
                .mapToLong(e -> ((Number) e.get("amount")).longValue()).sum();
        long outSum = all.stream().filter(e -> "OUT".equals(e.get("direction")))
                .mapToLong(e -> ((Number) e.get("amount")).longValue()).sum();
        data.put("filteredInAmount", inSum);
        data.put("filteredOutAmount", outSum);
        data.put("filteredNetAmount", inSum - outSum);
        data.put("funds", computeFunds(paymentRepository.findAll(), refundRepository.findAll()));
        return ok(data);
    }

    @GetMapping("/ledger/export")
    public ResponseEntity<byte[]> exportLedger(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String mode,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String dateFrom,
            @RequestParam(required = false) String dateTo) {
        Channel ch = enumOrNull(Channel.class, channel);
        ChannelMode md = enumOrNull(ChannelMode.class, mode);
        Instant from = parseDateStart(dateFrom);
        Instant to = parseDateEnd(dateTo);
        List<Map<String, Object>> rows = buildLedger(keyword, ch, md, type, from, to);
        StringBuilder csv = new StringBuilder();
        csv.append("时间,类型,方向,金额(元),状态,渠道,渠道模式,订单号,退款单号,商品/原因,渠道交易号\n");
        for (Map<String, Object> row : rows) {
            csv.append(csvCell(row.get("occurredAt"))).append(',')
                    .append(csvCell(row.get("type"))).append(',')
                    .append(csvCell(row.get("direction"))).append(',')
                    .append(new BigDecimal(((Number) row.get("amount")).longValue())
                            .movePointLeft(2).toPlainString()).append(',')
                    .append(csvCell(row.get("status"))).append(',')
                    .append(csvCell(row.get("channel"))).append(',')
                    .append(csvCell(row.get("channelMode"))).append(',')
                    .append(csvCell(row.get("outTradeNo"))).append(',')
                    .append(csvCell(row.get("outRefundNo"))).append(',')
                    .append(csvCell(row.get("subject"))).append(',')
                    .append(csvCell(row.get("channelTradeNo"))).append('\n');
        }
        byte[] bytes = csv.toString().getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("rilapay-ledger.csv", StandardCharsets.UTF_8).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(bytes);
    }

    private List<Map<String, Object>> buildLedger(String keyword, Channel ch, ChannelMode md, String type,
                                                  Instant from, Instant to) {
        List<PaymentOrder> orders = paymentRepository.findAll();
        List<RefundOrder> refunds = refundRepository.findAll();
        Map<String, PaymentOrder> orderByNo = orders.stream()
                .collect(Collectors.toMap(PaymentOrder::getOutTradeNo, Function.identity(), (a, b) -> a));
        List<Map<String, Object>> all = new ArrayList<>();
        String kw = keyword == null ? null : keyword.trim().toLowerCase();
        for (PaymentOrder o : orders) {
            if (o.getPaidAmount() <= 0 || o.getPaidAt() == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "PAY-" + o.getOutTradeNo());
            row.put("type", "PAYMENT");
            row.put("direction", "IN");
            row.put("amount", o.getPaidAmount());
            row.put("status", o.getStatus().name());
            row.put("channel", o.getChannel().name());
            row.put("channelMode", o.getChannelMode() == null ? null : o.getChannelMode().name());
            row.put("outTradeNo", o.getOutTradeNo());
            row.put("outRefundNo", null);
            row.put("subject", o.getSubject());
            row.put("channelTradeNo", o.getChannelTradeNo());
            row.put("occurredAt", Times.iso(o.getPaidAt()));
            all.add(row);
        }
        for (RefundOrder r : refunds) {
            PaymentOrder o = orderByNo.get(r.getOutTradeNo());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "REF-" + r.getOutRefundNo());
            row.put("type", "REFUND");
            row.put("direction", "OUT");
            row.put("amount", r.getRefundAmount());
            row.put("status", r.getStatus().name());
            row.put("channel", r.getChannel().name());
            row.put("channelMode", o == null || o.getChannelMode() == null ? null : o.getChannelMode().name());
            row.put("outTradeNo", r.getOutTradeNo());
            row.put("outRefundNo", r.getOutRefundNo());
            row.put("subject", r.getReason() == null || r.getReason().isBlank()
                    ? "订单退款" : r.getReason());
            row.put("channelTradeNo", r.getChannelRefundNo());
            row.put("occurredAt", Times.iso(r.getRefundedAt() != null ? r.getRefundedAt() : r.getCreatedAt()));
            row.put("refundStatus", r.getStatus().name());
            all.add(row);
        }
        return all.stream()
                .filter(e -> ch == null || ch.name().equals(e.get("channel")))
                .filter(e -> md == null || md.name().equals(e.get("channelMode")))
                .filter(e -> type == null || type.isBlank() || type.equalsIgnoreCase(String.valueOf(e.get("type"))))
                .filter(e -> {
                    if (from == null && to == null) {
                        return true;
                    }
                    Instant t = Times.parseIso(String.valueOf(e.get("occurredAt")));
                    return (from == null || !t.isBefore(from)) && (to == null || !t.isAfter(to));
                })
                .filter(e -> {
                    if (kw == null || kw.isBlank()) {
                        return true;
                    }
                    String hay = (String.valueOf(e.get("outTradeNo")) + " "
                            + String.valueOf(e.get("outRefundNo")) + " "
                            + String.valueOf(e.get("subject")) + " "
                            + String.valueOf(e.get("channelTradeNo"))).toLowerCase();
                    return hay.contains(kw);
                })
                .sorted(Comparator.comparing((Map<String, Object> e) ->
                        Times.parseIso(String.valueOf(e.get("occurredAt")))).reversed())
                .toList();
    }

    private String csvCell(Object value) {
        if (value == null) {
            return "";
        }
        String s = String.valueOf(value);
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    // ------------------------------------------------------------------ 事件 / 回调
    @GetMapping("/events")
    public ApiResponse<Map<String, Object>> events(@RequestParam(defaultValue = "100") int limit) {
        int safe = Math.min(200, Math.max(1, limit));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("notifies", notifyRepository.findTop100ByOrderByReceivedAtDesc().stream()
                .limit(safe).map(this::notifyMap).toList());
        data.put("outboxes", outboxRepository.findTop50ByOrderByOccurredAtDesc().stream()
                .limit(safe).map(this::outboxMap).toList());
        data.put("alerts", alertService.recent(safe).stream().map(this::alertMap).toList());
        return ok(data);
    }

    // ------------------------------------------------------------------ MOCK 模拟收银台
    @PostMapping("/mock/action")
    public ApiResponse<Map<String, Object>> mockAction(@RequestBody Map<String, Object> raw) {
        Map<String, String> body = new LinkedHashMap<>();
        raw.forEach((k, v) -> body.put(k, v == null ? null : String.valueOf(v)));
        Channel channel = enumOrNull(Channel.class, body.get("channel"));
        Map<String, Object> result = mockCashierController.action(body);
        return ok(result, channel);
    }

    @PostMapping("/mock/refund-fail")
    public ApiResponse<Map<String, Object>> mockRefundFail(@RequestParam String channel) {
        Channel ch = enumReq(Channel.class, channel, "channel");
        return ok(mockCashierController.refundFail(ch), ch);
    }

    // ------------------------------------------------------------------ 内部工具
    private PaymentOrder doCreateOrder(Map<String, Object> body, String userAgent) {
        Channel channel = enumReq(Channel.class, str(body, "channel"), "channel");
        Scene scene = enumReq(Scene.class, str(body, "scene"), "scene");
        long amount = longVal(body, "amount", 10L);
        String subject = str(body, "subject");
        if (subject == null || subject.isBlank()) {
            subject = "Rilapay 联调商品";
        }
        String description = str(body, "description");
        String outTradeNo = str(body, "outTradeNo");
        if (outTradeNo == null || outTradeNo.isBlank()) {
            outTradeNo = generateNo("T");
        }
        int expireMinutes = (int) longVal(body, "expireMinutes", 15);
        expireMinutes = Math.min(115, Math.max(5, expireMinutes));
        String expireAt = Times.iso(Instant.now().plusSeconds(expireMinutes * 60L));
        String clientIp = str(body, "clientIp");
        if ((clientIp == null || clientIp.isBlank()) && scene == Scene.H5) {
            clientIp = "127.0.0.1";
        }
        String openId = str(body, "openId");
        if ((openId == null || openId.isBlank()) && (scene == Scene.JSAPI || scene == Scene.MINI_PROGRAM)) {
            openId = "console_openid";
        }
        if (amount <= 0) {
            throw new ApiException(ApiCode.AMOUNT_INVALID, "amount 必须大于 0（单位：分）");
        }
        Dtos.CreatePaymentRequest request = new Dtos.CreatePaymentRequest(
                outTradeNo, channel, scene, amount, "CNY", subject, description, expireAt,
                clientIp, openId, str(body, "appId"), str(body, "returnUrl"), str(body, "attach"));
        Views.PaymentView view = paymentService.create(request,
                userAgent == null ? "RilapayConsole/1.0" : userAgent);
        return paymentService.requireOrder(view.outTradeNo());
    }

    private String generateNo(String prefix) {
        for (int i = 0; i < 8; i++) {
            String no = prefix + Times.compact(Instant.now())
                    + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
            if (paymentRepository.findByOutTradeNo(no).isEmpty()) {
                return no;
            }
        }
        return prefix + Times.compact(Instant.now()) + System.nanoTime() % 1000000;
    }

    private Map<String, Object> computeFunds(List<PaymentOrder> orders, List<RefundOrder> refunds) {
        LocalDate today = Times.localDate(Instant.now());
        long paidAmount = 0;
        long refundedAmount = 0;
        long refundingAmount = 0;
        long refundSuccessAmount = 0;
        long todayRefundAmount = 0;
        int paidOrderCount = 0;
        int pendingOrderCount = 0;
        int closedOrderCount = 0;
        int refundingOrderCount = 0;
        int refundedOrderCount = 0;
        int todayOrderCount = 0;
        int todayPaidCount = 0;
        long todayPaidAmount = 0;
        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        for (PaymentStatus status : PaymentStatus.values()) {
            statusCounts.put(status.name(), 0);
        }
        Instant todayStart = Times.startOfDay(today);
        Instant todayEnd = Times.endOfDay(today);
        for (PaymentOrder o : orders) {
            statusCounts.merge(o.getStatus().name(), 1, Integer::sum);
            if (o.getPaidAmount() > 0) {
                paidOrderCount++;
                paidAmount += o.getPaidAmount();
            }
            if (o.getStatus() == PaymentStatus.INIT || o.getStatus() == PaymentStatus.PAYING) {
                pendingOrderCount++;
            }
            if (o.getStatus() == PaymentStatus.CLOSED) {
                closedOrderCount++;
            }
            if (o.getStatus() == PaymentStatus.REFUNDING) {
                refundingOrderCount++;
            }
            if (o.getStatus() == PaymentStatus.REFUNDED) {
                refundedOrderCount++;
            }
            if (o.getCreatedAt() != null && !o.getCreatedAt().isBefore(todayStart) && !o.getCreatedAt().isAfter(todayEnd)) {
                todayOrderCount++;
            }
            if (o.getPaidAt() != null && !o.getPaidAt().isBefore(todayStart) && !o.getPaidAt().isAfter(todayEnd)) {
                todayPaidCount++;
                todayPaidAmount += o.getPaidAmount();
            }
        }
        int refundSuccessCount = 0;
        int refundFailCount = 0;
        for (RefundOrder r : refunds) {
            if (r.getStatus() == RefundStatus.SUCCESS) {
                refundSuccessCount++;
                refundedAmount += r.getRefundAmount();
                refundSuccessAmount += r.getRefundAmount();
                if (r.getRefundedAt() != null && !r.getRefundedAt().isBefore(todayStart)
                        && !r.getRefundedAt().isAfter(todayEnd)) {
                    todayRefundAmount += r.getRefundAmount();
                }
            } else if (r.getStatus() == RefundStatus.APPLIED || r.getStatus() == RefundStatus.PROCESSING) {
                refundingAmount += r.getRefundAmount();
            } else if (r.getStatus() == RefundStatus.FAIL) {
                refundFailCount++;
            }
        }

        Map<Channel, List<PaymentOrder>> ordersByChannel = orders.stream()
                .collect(Collectors.groupingBy(PaymentOrder::getChannel, () -> new EnumMap<>(Channel.class),
                        Collectors.toList()));
        List<Map<String, Object>> byChannel = new ArrayList<>();
        for (Channel ch : Channel.values()) {
            List<PaymentOrder> list = ordersByChannel.getOrDefault(ch, List.of());
            long cPaid = list.stream().mapToLong(PaymentOrder::getPaidAmount).sum();
            List<RefundOrder> cRefunds = refunds.stream().filter(r -> r.getChannel() == ch).toList();
            long cRefunded = cRefunds.stream().filter(r -> r.getStatus() == RefundStatus.SUCCESS)
                    .mapToLong(RefundOrder::getRefundAmount).sum();
            long cRefunding = cRefunds.stream()
                    .filter(r -> r.getStatus() == RefundStatus.APPLIED || r.getStatus() == RefundStatus.PROCESSING)
                    .mapToLong(RefundOrder::getRefundAmount).sum();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("channel", ch.name());
            item.put("label", ch.label());
            item.put("mode", channelRegistry.modeOf(ch).name());
            item.put("orderCount", list.size());
            item.put("paidOrderCount", list.stream().filter(o -> o.getPaidAmount() > 0).count());
            item.put("pendingCount", list.stream()
                    .filter(o -> o.getStatus() == PaymentStatus.INIT || o.getStatus() == PaymentStatus.PAYING).count());
            item.put("paidAmount", cPaid);
            item.put("refundedAmount", cRefunded);
            item.put("refundingAmount", cRefunding);
            item.put("netAmount", cPaid - cRefunded);
            byChannel.add(item);
        }

        Map<String, long[]> byModeRaw = new LinkedHashMap<>();
        for (PaymentOrder o : orders) {
            String mode = o.getChannelMode() == null ? "UNKNOWN" : o.getChannelMode().name();
            long[] agg = byModeRaw.computeIfAbsent(mode, k -> new long[4]);
            agg[0]++;
            if (o.getPaidAmount() > 0) {
                agg[1]++;
                agg[2] += o.getPaidAmount();
            }
        }
        for (RefundOrder r : refunds) {
            if (r.getStatus() == RefundStatus.SUCCESS) {
                PaymentOrder o = orders.stream().filter(x -> x.getOutTradeNo().equals(r.getOutTradeNo()))
                        .findFirst().orElse(null);
                String mode = o == null || o.getChannelMode() == null ? "UNKNOWN" : o.getChannelMode().name();
                long[] agg = byModeRaw.computeIfAbsent(mode, k -> new long[4]);
                agg[3] += r.getRefundAmount();
            }
        }
        List<Map<String, Object>> byMode = new ArrayList<>();
        byModeRaw.forEach((mode, agg) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("mode", mode);
            item.put("orderCount", agg[0]);
            item.put("paidOrderCount", agg[1]);
            item.put("paidAmount", agg[2]);
            item.put("refundedAmount", agg[3]);
            item.put("netAmount", agg[2] - agg[3]);
            byMode.add(item);
        });

        Map<String, Object> funds = new LinkedHashMap<>();
        List<Map<String, Object>> dailyTrend = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            LocalDate day = today.minusDays(i);
            Instant ds = Times.startOfDay(day);
            Instant de = Times.endOfDay(day);
            long dayPaid = orders.stream()
                    .filter(o -> o.getPaidAt() != null && !o.getPaidAt().isBefore(ds) && !o.getPaidAt().isAfter(de))
                    .mapToLong(PaymentOrder::getPaidAmount).sum();
            long dayRefund = refunds.stream()
                    .filter(r -> r.getStatus() == RefundStatus.SUCCESS && r.getRefundedAt() != null
                            && !r.getRefundedAt().isBefore(ds) && !r.getRefundedAt().isAfter(de))
                    .mapToLong(RefundOrder::getRefundAmount).sum();
            long dayOrders = orders.stream()
                    .filter(o -> o.getCreatedAt() != null && !o.getCreatedAt().isBefore(ds) && !o.getCreatedAt().isAfter(de))
                    .count();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.toString());
            point.put("label", day.getMonthValue() + "/" + day.getDayOfMonth());
            point.put("paidAmount", dayPaid);
            point.put("refundAmount", dayRefund);
            point.put("orderCount", dayOrders);
            dailyTrend.add(point);
        }
        funds.put("dailyTrend", dailyTrend);
        funds.put("orderCount", orders.size());
        funds.put("paidOrderCount", paidOrderCount);
        funds.put("pendingOrderCount", pendingOrderCount);
        funds.put("closedOrderCount", closedOrderCount);
        funds.put("refundingOrderCount", refundingOrderCount);
        funds.put("refundedOrderCount", refundedOrderCount);
        funds.put("paidAmount", paidAmount);
        funds.put("refundedAmount", refundedAmount);
        funds.put("refundingAmount", refundingAmount);
        funds.put("refundSuccessAmount", refundSuccessAmount);
        funds.put("netAmount", paidAmount - refundedAmount);
        funds.put("refundOrderCount", refunds.size());
        funds.put("refundSuccessCount", refundSuccessCount);
        funds.put("refundFailCount", refundFailCount);
        funds.put("todayOrderCount", todayOrderCount);
        funds.put("todayPaidCount", todayPaidCount);
        funds.put("todayPaidAmount", todayPaidAmount);
        funds.put("todayRefundAmount", todayRefundAmount);
        funds.put("statusCounts", statusCounts);
        funds.put("byChannel", byChannel);
        funds.put("byMode", byMode);
        return funds;
    }

    private List<Map<String, Object>> channelRuntimes() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ChannelRuntime runtime : channelRegistry.all()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("channel", runtime.channel().name());
            item.put("label", runtime.channel().label());
            item.put("mode", runtime.mode().name());
            item.put("available", runtime.adapter().capability().available());
            item.put("realReady", runtime.realReady());
            item.put("missingConfig", runtime.missingConfig());
            item.put("message", runtime.message());
            ChannelCapability cap = runtime.adapter().capability();
            item.put("reasonMessage", cap.reasonMessage());
            list.add(item);
        }
        return list;
    }

    private Map<String, Object> orderMap(PaymentOrder o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("outTradeNo", o.getOutTradeNo());
        m.put("channel", o.getChannel().name());
        m.put("channelMode", o.getChannelMode() == null ? null : o.getChannelMode().name());
        m.put("scene", o.getScene().name());
        m.put("status", o.getStatus().name());
        m.put("amount", o.getAmount());
        m.put("paidAmount", o.getPaidAmount());
        m.put("refundedAmount", o.getRefundedAmount());
        m.put("currency", o.getCurrency());
        m.put("subject", o.getSubject());
        m.put("description", o.getDescription());
        m.put("attach", o.getAttach());
        m.put("appId", o.getAppId());
        m.put("openId", o.getOpenId());
        m.put("clientIp", o.getClientIp());
        m.put("returnUrl", o.getReturnUrl());
        m.put("channelTradeNo", o.getChannelTradeNo());
        m.put("expireAt", Times.iso(o.getExpireAt()));
        m.put("createdAt", Times.iso(o.getCreatedAt()));
        m.put("paidAt", Times.iso(o.getPaidAt()));
        m.put("closedAt", Times.iso(o.getClosedAt()));
        m.put("closeReason", o.getCloseReason());
        m.put("nextAction", o.getNextAction() == null ? "NONE" : o.getNextAction().name());
        m.put("channelParams", parseParams(o.getChannelParamsJson()));
        m.put("prepayCreatedAt", Times.iso(o.getPrepayCreatedAt()));
        return m;
    }

    private Map<String, Object> parseParams(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = Json.fromJson(json,
                    new TypeToken<LinkedHashMap<String, Object>>() {
                    }.getType());
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception e) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("_raw", json);
            return fallback;
        }
    }

    private Map<String, Object> refundMap(RefundOrder r, PaymentOrder o) {
        PaymentOrder order = o;
        if (order == null) {
            order = paymentRepository.findByOutTradeNo(r.getOutTradeNo()).orElse(null);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("outRefundNo", r.getOutRefundNo());
        m.put("outTradeNo", r.getOutTradeNo());
        m.put("channel", r.getChannel().name());
        m.put("channelMode", order == null || order.getChannelMode() == null
                ? null : order.getChannelMode().name());
        m.put("status", r.getStatus().name());
        m.put("refundAmount", r.getRefundAmount());
        m.put("totalAmount", r.getTotalAmount());
        m.put("channelRefundNo", r.getChannelRefundNo());
        m.put("reason", r.getReason());
        m.put("attach", r.getAttach());
        m.put("createdAt", Times.iso(r.getCreatedAt()));
        m.put("refundedAt", Times.iso(r.getRefundedAt()));
        m.put("failCode", r.getFailCode());
        m.put("attemptCount", r.getAttemptCount());
        m.put("lastAttemptAt", Times.iso(r.getLastAttemptAt()));
        if (order != null) {
            m.put("orderStatus", order.getStatus().name());
            m.put("orderAmount", order.getAmount());
            m.put("orderPaidAmount", order.getPaidAmount());
            m.put("orderRefundedAmount", order.getRefundedAmount());
            m.put("orderSubject", order.getSubject());
        }
        return m;
    }

    private Map<String, Object> alertMap(AlertRecord a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("alertId", a.getAlertId());
        m.put("alertType", a.getAlertType());
        m.put("severity", a.getSeverity());
        m.put("outTradeNo", a.getOutTradeNo());
        m.put("summary", a.getSummary());
        m.put("detailJson", a.getDetailJson());
        m.put("createdAt", Times.iso(a.getCreatedAt()));
        return m;
    }

    private Map<String, Object> notifyMap(NotifyEventRecord n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.getId());
        m.put("dedupeKey", n.getDedupeKey());
        m.put("channel", n.getChannel() == null ? null : n.getChannel().name());
        m.put("eventId", n.getEventId());
        m.put("eventType", n.getEventType());
        m.put("bodyHash", n.getBodyHash());
        m.put("rawBody", n.getRawBody());
        m.put("headersJson", n.getHeadersJson());
        m.put("verifyResult", n.getVerifyResult());
        m.put("processStatus", n.getProcessStatus());
        m.put("attempts", n.getAttempts());
        m.put("note", n.getNote());
        m.put("receivedAt", Times.iso(n.getReceivedAt()));
        m.put("processedAt", Times.iso(n.getProcessedAt()));
        return m;
    }

    private Map<String, Object> outboxMap(OutboxEvent e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("eventId", e.getEventId());
        m.put("eventType", e.getEventType());
        m.put("channel", e.getChannel() == null ? null : e.getChannel().name());
        m.put("outTradeNo", e.getOutTradeNo());
        m.put("outRefundNo", e.getOutRefundNo());
        m.put("sequence", e.getSequence());
        m.put("payload", e.getPayload());
        m.put("occurredAt", Times.iso(e.getOccurredAt()));
        m.put("status", e.getStatus() == null ? null : e.getStatus().name());
        m.put("attempts", e.getAttempts());
        m.put("nextRetryAt", Times.iso(e.getNextRetryAt()));
        m.put("lastError", e.getLastError());
        m.put("createdAt", Times.iso(e.getCreatedAt()));
        m.put("pushedAt", Times.iso(e.getPushedAt()));
        return m;
    }

    private <T> ApiResponse<T> ok(T data) {
        return ApiResponse.ok(data, null, RequestContext.requestId(), RequestContext.traceId());
    }

    private <T> ApiResponse<T> ok(T data, Channel channel) {
        return ApiResponse.ok(data, channel, RequestContext.requestId(), RequestContext.traceId());
    }

    private String str(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? null : String.valueOf(v).trim();
    }

    private long longVal(Map<String, Object> body, String key, long def) {
        String s = str(body, key);
        if (s == null || s.isBlank()) {
            return def;
        }
        try {
            return new BigDecimal(s).longValue();
        } catch (Exception e) {
            throw new ApiException(ApiCode.PARAM_INVALID, key + " 必须为数字");
        }
    }

    private boolean boolVal(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        if (v instanceof Boolean b) {
            return b;
        }
        return v != null && "true".equalsIgnoreCase(String.valueOf(v));
    }

    private <E extends Enum<E>> E enumOrNull(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase());
        } catch (Exception e) {
            throw new ApiException(ApiCode.PARAM_INVALID, "非法枚举值: " + value);
        }
    }

    private <E extends Enum<E>> E enumReq(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ApiException(ApiCode.PARAM_INVALID, field + " 必填");
        }
        return enumOrNull(type, value);
    }

    private Instant parseDateStart(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Times.startOfDay(LocalDate.parse(text.trim()));
        } catch (Exception e) {
            throw new ApiException(ApiCode.PARAM_INVALID, "dateFrom 格式必须为 yyyy-MM-dd");
        }
    }

    private Instant parseDateEnd(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Times.endOfDay(LocalDate.parse(text.trim()));
        } catch (Exception e) {
            throw new ApiException(ApiCode.PARAM_INVALID, "dateTo 格式必须为 yyyy-MM-dd");
        }
    }
}
