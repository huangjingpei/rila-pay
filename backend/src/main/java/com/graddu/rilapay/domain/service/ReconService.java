package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.channel.model.BillCommand;
import com.graddu.rilapay.channel.model.BillResult;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Ids;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.config.LocalServerAddress;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.entity.ReconDiff;
import com.graddu.rilapay.domain.entity.ReconTask;
import com.graddu.rilapay.domain.entity.RefundOrder;
import com.graddu.rilapay.domain.entity.StatementFile;
import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.DiffType;
import com.graddu.rilapay.domain.enums.HandleStatus;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.enums.TaskStatus;
import com.graddu.rilapay.domain.repository.PaymentOrderRepository;
import com.graddu.rilapay.domain.repository.ReconDiffRepository;
import com.graddu.rilapay.domain.repository.ReconTaskRepository;
import com.graddu.rilapay.domain.repository.RefundOrderRepository;
import com.graddu.rilapay.domain.repository.StatementFileRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 对账（02 §2.10~2.13）：账单下载 → 解析 → 逐笔比对 → 差异落库 → recon.completed 事件。
 */
@Slf4j
@Service
public class ReconService {

    private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    private final ReconTaskRepository taskRepository;
    private final ReconDiffRepository diffRepository;
    private final StatementFileRepository statementRepository;
    private final PaymentOrderRepository paymentRepository;
    private final RefundOrderRepository refundOrderRepository;
    private final ChannelRegistry channelRegistry;
    private final EventService eventService;
    private final AlertService alertService;
    private final LocalServerAddress address;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "recon-worker");
        thread.setDaemon(true);
        return thread;
    });

    public ReconService(ReconTaskRepository taskRepository, ReconDiffRepository diffRepository,
                        StatementFileRepository statementRepository, PaymentOrderRepository paymentRepository,
                        RefundOrderRepository refundOrderRepository,
                        ChannelRegistry channelRegistry, EventService eventService, AlertService alertService,
                        LocalServerAddress address) {
        this.taskRepository = taskRepository;
        this.diffRepository = diffRepository;
        this.statementRepository = statementRepository;
        this.paymentRepository = paymentRepository;
        this.refundOrderRepository = refundOrderRepository;
        this.channelRegistry = channelRegistry;
        this.eventService = eventService;
        this.alertService = alertService;
        this.address = address;
    }

    public Dtos.ReconTaskData create(Dtos.ReconCreateRequest request) {
        if (request.billDate() == null || !DATE.matcher(request.billDate()).matches()) {
            throw new ApiException(ApiCode.PARAM_INVALID, "billDate 格式必须为 yyyy-MM-dd");
        }
        LocalDate billDate = LocalDate.parse(request.billDate());
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        LocalDate yesterday = today.minusDays(1);
        if (request.channel() == null) {
            throw new ApiException(ApiCode.PARAM_INVALID, "channel 必填");
        }
        boolean mockMode = channelRegistry.modeOf(request.channel()).isSimulated();
        // MOCK/沙箱渠道没有真实的日终出账时间，允许对当天发起对账，便于联调；真实渠道仍要求 T-1
        LocalDate latestAllowed = mockMode ? today : yesterday;
        if (billDate.isAfter(latestAllowed)) {
            throw new ApiException(ApiCode.BILL_NOT_READY, "只能对 T-1 及更早的账单发起对账");
        }
        BillType billType = request.billType() == null ? BillType.TRADE : request.billType();
        boolean force = Boolean.TRUE.equals(request.force());

        Optional<ReconTask> existing = taskRepository
                .findByBillDateAndChannelAndBillType(billDate, request.channel(), billType);
        if (existing.isPresent() && !force) {
            return toView(existing.get(), true);
        }

        ReconTask task = existing.orElseGet(ReconTask::new);
        task.setTaskId(existing.map(ReconTask::getTaskId).orElse(Ids.taskId()));
        task.setBillDate(billDate);
        task.setChannel(request.channel());
        task.setBillType(billType);
        task.setStatus(TaskStatus.RUNNING);
        task.setCreatedAt(Instant.now());
        task.setStartedAt(null);
        task.setFinishedAt(null);
        task.setChannelCount(0);
        task.setLocalCount(0);
        task.setMatchedCount(0);
        task.setDiffCount(0);
        task.setChannelAmount(0);
        task.setLocalAmount(0);
        task.setErrorCode(null);
        task = taskRepository.save(task);
        if (force) {
            diffRepository.deleteAll(diffRepository.findByTaskId(task.getTaskId()));
        }

        String taskId = task.getTaskId();
        executor.submit(() -> run(taskId));
        log.info("对账任务已创建 taskId={} billDate={} channel={} force={}", taskId, billDate, request.channel(), force);
        return toView(task, existing.isPresent());
    }

    void run(String taskId) {
        ReconTask task = taskRepository.findByTaskId(taskId).orElseThrow();
        task.setStartedAt(Instant.now());
        task = taskRepository.save(task);
        try {
            BillResult bill = channelRegistry.adapter(task.getChannel())
                    .downloadBill(new BillCommand(task.getBillDate(), task.getChannel(), task.getBillType()));
            saveStatement(bill);

            List<BillParser.BillRecord> channelRecords = BillParser.parse(task.getChannel(),
                    new String(bill.content(), StandardCharsets.UTF_8));
            Channel taskChannel = task.getChannel();
            List<PaymentOrder> localOrders = paymentRepository.findByPaidAtBetween(
                            Times.startOfDay(task.getBillDate()), Times.endOfDay(task.getBillDate()))
                    .stream().filter(o -> o.getChannel() == taskChannel).toList();

            Map<String, BillParser.BillRecord> channelMap = new LinkedHashMap<>();
            for (BillParser.BillRecord record : channelRecords) {
                channelMap.merge(record.outTradeNo(), record, (a, b) -> new BillParser.BillRecord(
                        a.outTradeNo(), a.channelTradeNo(), a.amount() + b.amount(),
                        a.refundAmount() + b.refundAmount(), a.status(), mergeRefundDetails(a, b)));
            }

            List<ReconDiff> diffs = new ArrayList<>();
            int matched = 0;
            long channelAmount = 0;
            long localAmount = 0;
            for (PaymentOrder order : localOrders) {
                localAmount += order.getPaidAmount();
                if (order.getCurrency() != null && !"CNY".equalsIgnoreCase(order.getCurrency())) {
                    alertService.alert("CURRENCY_MISMATCH", AlertService.CRITICAL, order.getOutTradeNo(),
                            "对账发现非 CNY 订单，需人工核对",
                            AlertService.detail("currency", order.getCurrency(), "taskId", task.getTaskId(),
                                    "paidAmount", order.getPaidAmount()));
                }
                BillParser.BillRecord channelRecord = channelMap.remove(order.getOutTradeNo());
                if (channelRecord == null) {
                    diffs.add(diff(task, DiffType.LOCAL_ONLY, order.getOutTradeNo(), order.getChannelTradeNo(),
                            order.getPaidAmount(), 0L, order.getStatus().name(), null));
                    continue;
                }
                channelAmount += channelRecord.amount();
                if (channelRecord.amount() != order.getPaidAmount()) {
                    diffs.add(diff(task, DiffType.AMOUNT_MISMATCH, order.getOutTradeNo(),
                            channelRecord.channelTradeNo(), order.getPaidAmount(), channelRecord.amount(),
                            order.getStatus().name(), channelRecord.status()));
                } else if (refundDiff(task, order, channelRecord, diffs)) {
                    // 退款逐笔比对已把差异写入 diffs
                } else if (order.getStatus() != PaymentStatus.PAID && order.getStatus() != PaymentStatus.REFUNDING
                        && order.getStatus() != PaymentStatus.REFUNDED) {
                    diffs.add(diff(task, DiffType.STATUS_MISMATCH, order.getOutTradeNo(),
                            channelRecord.channelTradeNo(), order.getPaidAmount(), channelRecord.amount(),
                            order.getStatus().name(), channelRecord.status()));
                } else {
                    matched++;
                }
            }
            for (BillParser.BillRecord orphan : channelMap.values()) {
                channelAmount += orphan.amount();
                diffs.add(diff(task, DiffType.CHANNEL_ONLY, orphan.outTradeNo(), orphan.channelTradeNo(),
                        0L, orphan.amount(), null, orphan.status()));
            }

            diffRepository.saveAll(diffs);
            Metrics.inc(Metrics.RECON_TASK);
            Metrics.add(Metrics.RECON_DIFF, diffs.size());
            if (!diffs.isEmpty()) {
                alertService.alert("RECON_DIFF", AlertService.ERROR, "RECON-" + task.getTaskId(),
                        "对账发现 " + diffs.size() + " 条差异，需核对",
                        AlertService.detail("taskId", task.getTaskId(),
                                "billDate", task.getBillDate().toString(),
                                "channel", task.getChannel(),
                                "diffCount", diffs.size(),
                                "channelCount", channelRecords.size(),
                                "localCount", localOrders.size(),
                                "byType", diffs.stream().collect(java.util.stream.Collectors.groupingBy(
                                        d -> d.getDiffType().name(), LinkedHashMap::new,
                                        java.util.stream.Collectors.counting()))));
            }
            task.setStatus(TaskStatus.SUCCESS);
            task.setChannelCount(channelRecords.size());
            task.setLocalCount(localOrders.size());
            task.setMatchedCount(matched);
            task.setDiffCount(diffs.size());
            task.setChannelAmount(channelAmount);
            task.setLocalAmount(localAmount);
            task.setFinishedAt(Instant.now());
            taskRepository.save(task);

            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("taskId", task.getTaskId());
            extra.put("billDate", task.getBillDate().toString());
            extra.put("totalCount", channelRecords.size());
            extra.put("diffCount", diffs.size());
            extra.put("channel", task.getChannel());
            extra.put("outTradeNo", "RECON-" + task.getTaskId());
            eventService.publish(com.graddu.rilapay.domain.enums.EventType.RECON_COMPLETED, null, null, extra);
            log.info("对账完成 taskId={} channelCount={} localCount={} matched={} diff={}", task.getTaskId(),
                    channelRecords.size(), localOrders.size(), matched, diffs.size());
        } catch (ChannelException e) {
            fail(task, e.error().code().code(), e.error().rawMessage());
        } catch (Exception e) {
            fail(task, ApiCode.RECON_FAILED.code(), e.getMessage());
        }
    }

    /**
     * 退款逐笔比对：账单带退款单号时按 {@code outRefundNo} 逐笔核对（本地有渠道无、渠道有本地无、金额不符），
     * 账单不带明细时退回订单级聚合口径。返回是否发现退款差异。
     */
    private boolean refundDiff(ReconTask task, PaymentOrder order, BillParser.BillRecord channelRecord,
                               List<ReconDiff> diffs) {
        List<RefundOrder> localRefunds = refundOrderRepository.findByOutTradeNo(order.getOutTradeNo()).stream()
                .filter(r -> r.getStatus() == RefundStatus.SUCCESS || r.getStatus() == RefundStatus.PROCESSING)
                .toList();
        Map<String, Long> channelRefunds = channelRecord.refundDetails();
        if (!channelRefunds.isEmpty()) {
            boolean found = false;
            java.util.Set<String> localNos = new java.util.HashSet<>();
            for (RefundOrder refund : localRefunds) {
                localNos.add(refund.getOutRefundNo());
                Long channelRefund = channelRefunds.get(refund.getOutRefundNo());
                if (channelRefund == null) {
                    found = true;
                    ReconDiff row = diff(task, DiffType.REFUND_MISMATCH, order.getOutTradeNo(),
                            channelRecord.channelTradeNo(), refund.getRefundAmount(), 0L,
                            refund.getStatus().name(), "NOT_FOUND");
                    row.setHandleRemark("outRefundNo=" + refund.getOutRefundNo() + " 账单中无此退款单");
                    diffs.add(row);
                } else if (channelRefund != refund.getRefundAmount()) {
                    found = true;
                    ReconDiff row = diff(task, DiffType.REFUND_MISMATCH, order.getOutTradeNo(),
                            channelRecord.channelTradeNo(), refund.getRefundAmount(), channelRefund,
                            refund.getStatus().name(), "SUCCESS");
                    row.setHandleRemark("outRefundNo=" + refund.getOutRefundNo());
                    diffs.add(row);
                }
            }
            for (Map.Entry<String, Long> entry : channelRefunds.entrySet()) {
                if (!localNos.contains(entry.getKey())) {
                    found = true;
                    ReconDiff row = diff(task, DiffType.REFUND_MISMATCH, order.getOutTradeNo(),
                            channelRecord.channelTradeNo(), 0L, entry.getValue(), null, "SUCCESS");
                    row.setHandleRemark("outRefundNo=" + entry.getKey() + " 本地无此退款单");
                    diffs.add(row);
                }
            }
            return found;
        }
        if (channelRecord.refundAmount() != order.getRefundedAmount()
                && (channelRecord.refundAmount() > 0 || order.getRefundedAmount() > 0)) {
            diffs.add(diff(task, DiffType.REFUND_MISMATCH, order.getOutTradeNo(),
                    channelRecord.channelTradeNo(), order.getRefundedAmount(), channelRecord.refundAmount(),
                    order.getStatus().name(), channelRecord.status()));
            return true;
        }
        return false;
    }

    private Map<String, Long> mergeRefundDetails(BillParser.BillRecord a, BillParser.BillRecord b) {
        if (a.refundDetails().isEmpty()) {
            return b.refundDetails();
        }
        Map<String, Long> merged = new LinkedHashMap<>(a.refundDetails());
        b.refundDetails().forEach((k, v) -> merged.merge(k, v, Long::sum));
        return merged;
    }

    private void fail(ReconTask task, String errorCode, String message) {
        log.error("对账任务失败 taskId={} code={} msg={}", task.getTaskId(), errorCode, message);
        task.setStatus(TaskStatus.FAIL);
        task.setErrorCode(errorCode);
        task.setFinishedAt(Instant.now());
        taskRepository.save(task);
    }

    private void saveStatement(BillResult bill) {
        try {
            Path dir = Path.of("data", "statements");
            Files.createDirectories(dir);
            Path file = dir.resolve(bill.fileName());
            Files.write(file, bill.content());
            StatementFile statement = new StatementFile();
            statement.setBillDate(bill.billDate());
            statement.setChannel(bill.channel());
            statement.setBillType(bill.billType());
            statement.setFilePath(file.toAbsolutePath().toString());
            statement.setFileUrl(address.publicBase() + "/v1/statements/" + bill.billDate()
                    + "/download?channel=" + bill.channel() + "&billType=" + bill.billType());
            statement.setChecksum(bill.checksum());
            List<BillParser.BillRecord> records = BillParser.parse(bill.channel(),
                    new String(bill.content(), StandardCharsets.UTF_8));
            statement.setRecordCount(records.size());
            statement.setTotalAmount(records.stream().mapToLong(BillParser.BillRecord::amount).sum());
            statement.setRefundAmount(records.stream().mapToLong(BillParser.BillRecord::refundAmount).sum());
            statement.setCreatedAt(Instant.now());
            statement.setUrlExpireAt(Instant.now().plusSeconds(3600));
            statementRepository.save(statement);
        } catch (Exception e) {
            log.warn("账单文件落盘失败: {}", e.getMessage());
        }
    }

    private ReconDiff diff(ReconTask task, DiffType type, String outTradeNo, String channelTradeNo,
                           long localAmount, long channelAmount, String localStatus, String channelStatus) {
        ReconDiff diff = new ReconDiff();
        diff.setDiffId(Ids.diffId());
        diff.setTaskId(task.getTaskId());
        diff.setBillDate(task.getBillDate());
        diff.setChannel(task.getChannel());
        diff.setDiffType(type);
        diff.setOutTradeNo(outTradeNo);
        diff.setChannelTradeNo(channelTradeNo);
        diff.setLocalAmount(localAmount);
        diff.setChannelAmount(channelAmount);
        diff.setLocalStatus(localStatus);
        diff.setChannelStatus(channelStatus);
        diff.setHandleStatus(HandleStatus.PENDING);
        diff.setCreatedAt(Instant.now());
        return diff;
    }

    /** 控制台：对账任务列表（按日期筛选；不传则返回最近 100 条）。 */
    public List<Dtos.ReconTaskData> list(LocalDate billDate) {
        List<ReconTask> tasks = billDate == null
                ? taskRepository.findTop100ByOrderByCreatedAtDesc()
                : taskRepository.findByBillDateOrderByCreatedAtDesc(billDate);
        return tasks.stream().map(t -> toView(t, false)).toList();
    }

    /** 控制台：某个对账任务的全部差异明细（不按账单日期全量扫）。 */
    public List<Dtos.DiffData> diffsByTask(String taskId) {
        return diffRepository.findByTaskId(taskId).stream().map(this::toView).toList();
    }

    public Dtos.ReconTaskData get(String taskId) {
        ReconTask task = taskRepository.findByTaskId(taskId)
                .orElseThrow(() -> new ApiException(ApiCode.ORDER_NOT_FOUND, "对账任务不存在: " + taskId));
        return toView(task, false);
    }

    public Dtos.PageData<Dtos.DiffData> diffs(String billDate, Channel channel, DiffType diffType,
                                              HandleStatus handleStatus, int pageNo, int pageSize) {
        if (billDate == null || !DATE.matcher(billDate).matches()) {
            throw new ApiException(ApiCode.PARAM_INVALID, "billDate 格式必须为 yyyy-MM-dd");
        }
        int safePage = Math.max(1, pageNo);
        int safeSize = Math.min(200, Math.max(1, pageSize));
        List<ReconDiff> all = diffRepository.findByBillDateOrderByCreatedAtDesc(LocalDate.parse(billDate)).stream()
                .filter(d -> channel == null || d.getChannel() == channel)
                .filter(d -> diffType == null || d.getDiffType() == diffType)
                .filter(d -> handleStatus == null || d.getHandleStatus() == handleStatus)
                .toList();
        int from = Math.min((safePage - 1) * safeSize, all.size());
        int to = Math.min(from + safeSize, all.size());
        List<Dtos.DiffData> list = all.subList(from, to).stream().map(this::toView).toList();
        return new Dtos.PageData<>(list, safePage, safeSize, all.size(), to < all.size());
    }

    public Dtos.StatementData statement(String billDate, Channel channel, BillType billType) {
        LocalDate date = LocalDate.parse(billDate);
        StatementFile file = statementRepository
                .findTopByBillDateAndChannelAndBillTypeOrderByCreatedAtDesc(date, channel, billType)
                .orElseThrow(() -> new ApiException(ApiCode.BILL_NOT_READY, "账单文件尚未生成，请先发起对账"));
        return new Dtos.StatementData(file.getBillDate().toString(), file.getChannel(), file.getBillType(),
                file.getFileUrl(), Times.iso(file.getUrlExpireAt()), file.getChecksum(),
                file.getRecordCount(), file.getTotalAmount(), file.getRefundAmount());
    }

    public byte[] readStatement(String billDate, Channel channel, BillType billType) {
        StatementFile file = statementRepository
                .findTopByBillDateAndChannelAndBillTypeOrderByCreatedAtDesc(LocalDate.parse(billDate), channel, billType)
                .orElseThrow(() -> new ApiException(ApiCode.BILL_NOT_READY, "账单文件不存在"));
        try {
            return Files.readAllBytes(Path.of(file.getFilePath()));
        } catch (Exception e) {
            throw new ApiException(ApiCode.RECON_FAILED, "账单文件读取失败: " + e.getMessage());
        }
    }

    private Dtos.ReconTaskData toView(ReconTask task, boolean reused) {
        return new Dtos.ReconTaskData(task.getTaskId(), task.getBillDate().toString(), task.getChannel(),
                task.getBillType(), task.getStatus(), reused, Times.iso(task.getCreatedAt()),
                task.getChannelCount(), task.getLocalCount(), task.getMatchedCount(), task.getDiffCount(),
                task.getChannelAmount(), task.getLocalAmount(), Times.iso(task.getStartedAt()),
                Times.iso(task.getFinishedAt()), task.getErrorCode());
    }

    private Dtos.DiffData toView(ReconDiff diff) {
        return new Dtos.DiffData(diff.getDiffId(), diff.getBillDate().toString(), diff.getChannel(),
                diff.getDiffType(), diff.getOutTradeNo(), diff.getChannelTradeNo(), diff.getLocalAmount(),
                diff.getChannelAmount(), diff.getLocalStatus(), diff.getChannelStatus(), diff.getHandleStatus(),
                diff.getHandleRemark(), Times.iso(diff.getCreatedAt()), Times.iso(diff.getHandledAt()));
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
