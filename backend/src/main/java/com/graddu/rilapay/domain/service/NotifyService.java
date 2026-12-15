package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.channel.PaymentChannelAdapter;
import com.graddu.rilapay.channel.model.NotifyResult;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Crypto;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.domain.entity.NotifyEventRecord;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.EventType;
import com.graddu.rilapay.domain.repository.NotifyEventRecordRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台回调入口编排：验签 → 解密 → 幂等（channel + eventId）→ 状态机 → 记录。
 * 处理失败会向上抛出，让平台按其策略重试；本地另有查单补偿兜底。
 * 幂等判定的语义是「处理成功过」，不是「见过」：只有 PROCESSED/IGNORED（以及已放弃的 DEAD）才短路，
 * FAILED 与超时的 PROCESSING 允许平台重投后重新处理（01 §2.7 第 4 条）。
 */
@Slf4j
@Service
public class NotifyService {

    /** 处理成功或已明确放弃的状态：再次收到同一 eventId 直接应答成功。 */
    private static final Set<String> SETTLED = Set.of("PROCESSED", "IGNORED", "DEAD");
    /** 同一事件最多处理次数，超过后置 DEAD（写错误日志 + NOTIFY_DEAD 指标），等待人工介入。 */
    private static final int MAX_ATTEMPTS = 5;
    /** PROCESSING 超过该时长视为「处理它的进程已崩溃」，允许重投重新处理。 */
    private static final Duration PROCESSING_STALE = Duration.ofSeconds(30);

    private final ChannelRegistry channelRegistry;
    private final NotifyEventRecordRepository notifyRepository;
    private final PaymentService paymentService;
    private final RefundService refundService;

    public NotifyService(ChannelRegistry channelRegistry, NotifyEventRecordRepository notifyRepository,
                         PaymentService paymentService, RefundService refundService) {
        this.channelRegistry = channelRegistry;
        this.notifyRepository = notifyRepository;
        this.paymentService = paymentService;
        this.refundService = refundService;
    }

    public void handle(Channel channel, Map<String, String> headers, String body, String contentType) {
        PaymentChannelAdapter adapter = channelRegistry.adapter(channel);
        NotifyResult notify;
        try {
            notify = adapter.parseNotify(headers, body, contentType);
        } catch (ChannelException e) {
            record(channel, "UNKNOWN-" + Crypto.sha256Hex(body).substring(0, 16), null, body, headers,
                    "FAIL", "REJECTED", e.error().rawCode() + ":" + e.error().rawMessage());
            log.error("回调验签/解密失败 channel={} code={} msg={}", channel, e.error().rawCode(),
                    e.error().rawMessage());
            throw e.toApiException();
        }

        NotifyEventRecord record = claim(channel, notify, body, headers);
        if (record == null) {
            return;
        }

        try {
            if (notify.eventType() == null) {
                update(record, "IGNORED", "非成功类通知，忽略: " + notify.rawEventType());
            } else if (notify.eventType() == EventType.PAYMENT_SUCCEEDED) {
                paymentService.applyPaymentNotify(notify.outTradeNo(), notify.amount(), notify.currencyOrDefault(),
                        notify.channelTradeNo(), notify.occurredAt(), notify.payMethod(), notify.payerOpenId());
                update(record, "PROCESSED", null);
            } else if (notify.eventType() == EventType.REFUND_SUCCEEDED
                    || notify.eventType() == EventType.REFUND_FAILED) {
                refundService.applyRefundNotify(notify);
                update(record, "PROCESSED", null);
            } else {
                update(record, "IGNORED", "未处理的事件类型");
            }
        } catch (ApiException e) {
            Metrics.inc(Metrics.NOTIFY_FAILED);
            update(record, "FAILED", e.getMessage());
            throw e;
        }
    }

    /**
     * 领取处理权。返回 null 表示本次不应再处理（已成功、正在处理或已死信），按幂等应答成功。
     */
    private NotifyEventRecord claim(Channel channel, NotifyResult notify, String body, Map<String, String> headers) {
        String dedupeKey = channel.name() + ":" + notify.eventId();
        NotifyEventRecord existing = notifyRepository.findByDedupeKey(dedupeKey).orElse(null);
        if (existing == null) {
            return record(channel, notify.eventId(), notify.rawEventType(), body, headers, "PASS", "PROCESSING", null);
        }
        if (SETTLED.contains(existing.getProcessStatus())) {
            log.info("回调已处理，幂等应答成功 channel={} eventId={} status={}", channel, notify.eventId(),
                    existing.getProcessStatus());
            return null;
        }
        if ("PROCESSING".equals(existing.getProcessStatus()) && !stale(existing)) {
            log.info("回调正在处理中，幂等应答成功 channel={} eventId={}", channel, notify.eventId());
            return null;
        }
        notifyRepository.incrementAttempts(dedupeKey);
        NotifyEventRecord retried = notifyRepository.findByDedupeKey(dedupeKey).orElse(existing);
        if (retried.getAttempts() > MAX_ATTEMPTS) {
            markDead(retried, retried.getAttempts());
            log.error("回调处理失败已达 {} 次，置 DEAD 等待人工介入 channel={} eventId={}",
                    retried.getAttempts(), channel, notify.eventId());
            return null;
        }
        log.warn("回调重投，重新处理 channel={} eventId={} attempts={} previousStatus={}", channel, notify.eventId(),
                retried.getAttempts(), existing.getProcessStatus());
        return retried;
    }

    private boolean stale(NotifyEventRecord record) {
        return record.getReceivedAt() == null || record.getReceivedAt().isBefore(Instant.now().minus(PROCESSING_STALE));
    }

    private void markDead(NotifyEventRecord record, int attempts) {
        Metrics.inc(Metrics.NOTIFY_DEAD);
        update(record, "DEAD", "处理失败 " + attempts + " 次，已停止重试，需人工核对");
    }

    private NotifyEventRecord record(Channel channel, String eventId, String eventType, String body,
                                     Map<String, String> headers, String verifyResult, String processStatus,
                                     String note) {
        NotifyEventRecord record = new NotifyEventRecord();
        record.setDedupeKey(channel.name() + ":" + eventId);
        record.setChannel(channel);
        record.setEventId(eventId);
        record.setEventType(eventType);
        record.setBodyHash(Crypto.sha256Hex(body));
        record.setRawBody(body);
        record.setHeadersJson(Json.toJson(headers));
        record.setVerifyResult(verifyResult);
        record.setProcessStatus(processStatus);
        record.setAttempts(1);
        record.setNote(note == null ? null : note.substring(0, Math.min(255, note.length())));
        record.setReceivedAt(Instant.now());
        try {
            return notifyRepository.save(record);
        } catch (DataIntegrityViolationException e) {
            log.info("回调并发重复，忽略 eventId={}", eventId);
            return null;
        }
    }

    private void update(NotifyEventRecord record, String status, String note) {
        record.setProcessStatus(status);
        record.setProcessedAt(Instant.now());
        if (note != null) {
            record.setNote(note.substring(0, Math.min(255, note.length())));
        }
        notifyRepository.save(record);
    }

    public List<NotifyEventRecord> recent() {
        return notifyRepository.findTop100ByOrderByReceivedAtDesc();
    }
}
