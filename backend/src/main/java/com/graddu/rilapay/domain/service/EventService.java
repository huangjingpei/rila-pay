package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.common.Ids;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.LocalServerAddress;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.entity.OutboxEvent;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.entity.RefundOrder;
import com.graddu.rilapay.domain.enums.EventType;
import com.graddu.rilapay.domain.enums.OutboxStatus;
import com.graddu.rilapay.domain.repository.OutboxEventRepository;
import com.graddu.rilapay.domain.view.PayViews;
import com.graddu.rilapay.domain.view.Views;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 事件机制（02 文档第 3 章）：
 * 状态机迁移成功后写 outbox（同库事务）→ 异步至少一次投递 → 失败按 10s/30s/1m... 重试 → 8 次进死信。
 */
@Slf4j
@Service
public class EventService {

    private final OutboxEventRepository outboxRepository;
    private final RilapayProperties properties;
    private final LocalServerAddress address;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public EventService(OutboxEventRepository outboxRepository, RilapayProperties properties,
                        LocalServerAddress address) {
        this.outboxRepository = outboxRepository;
        this.properties = properties;
        this.address = address;
    }

    @Transactional
    public void publish(EventType type, PaymentOrder payment, RefundOrder refund,
                        Map<String, Object> extra) {
        doPublish(type, payment, refund, extra);
    }

    /**
     * 独立事务发布：用于「回调已判定异常、随后要抛错让平台重试」的场景，
     * 保证异常事件不会随业务事务回滚而丢失。
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void publishIndependent(EventType type, PaymentOrder payment, RefundOrder refund,
                                   Map<String, Object> extra) {
        doPublish(type, payment, refund, extra);
    }

    private synchronized void doPublish(EventType type, PaymentOrder payment, RefundOrder refund,
                                        Map<String, Object> extra) {
        String outTradeNo = payment != null ? payment.getOutTradeNo()
                : refund != null ? refund.getOutTradeNo()
                : String.valueOf(extra == null ? "GLOBAL" : extra.getOrDefault("outTradeNo", "GLOBAL"));
        com.graddu.rilapay.domain.enums.Channel channel = payment != null ? payment.getChannel()
                : refund != null ? refund.getChannel()
                : extra != null && extra.get("channel") instanceof com.graddu.rilapay.domain.enums.Channel c
                        ? c : com.graddu.rilapay.domain.enums.Channel.WECHAT;
        long sequence = outboxRepository.maxSequence(outTradeNo) + 1;
        String eventId = Ids.eventId();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId);
        payload.put("eventType", type.wire());
        payload.put("eventVersion", "1.0");
        payload.put("occurredAt", Times.iso(Instant.now()));
        payload.put("sequence", sequence);
        payload.put("channel", channel);
        payload.put("outTradeNo", outTradeNo);
        if (refund != null) {
            payload.put("outRefundNo", refund.getOutRefundNo());
        }
        payload.put("payment", payment == null ? null : PayViews.of(payment));
        payload.put("refund", refund == null ? null : PayViews.of(refund, payment));
        if (extra != null && !extra.isEmpty()) {
            Map<String, Object> extraCopy = new LinkedHashMap<>(extra);
            extraCopy.remove("channel");
            extraCopy.remove("outTradeNo");
            if (!extraCopy.isEmpty()) {
                payload.put("extra", extraCopy);
            }
        }

        OutboxEvent event = new OutboxEvent();
        event.setEventId(eventId);
        event.setEventType(type.wire());
        event.setChannel(channel);
        event.setOutTradeNo(outTradeNo);
        event.setOutRefundNo(refund == null ? null : refund.getOutRefundNo());
        event.setSequence(sequence);
        event.setPayload(Json.toJson(payload));
        event.setOccurredAt(Instant.now());
        event.setStatus(OutboxStatus.PENDING);
        event.setNextRetryAt(Instant.now());
        event.setCreatedAt(Instant.now());
        outboxRepository.save(event);
        log.info("事件已产生 {} eventId={} outTradeNo={} seq={}", type.wire(), eventId, outTradeNo, sequence);
    }

    @Scheduled(fixedDelay = 1000L)
    public void dispatch() {
        if (!properties.getEvent().isEnabled()) {
            return;
        }
        List<OutboxEvent> due = outboxRepository
                .findTop20ByStatusAndNextRetryAtLessThanEqualOrderByIdAsc(OutboxStatus.PENDING, Instant.now());
        for (OutboxEvent event : due) {
            deliver(event);
        }
    }

    private void deliver(OutboxEvent event) {
        String target = properties.getEvent().getPushUrl();
        if (target == null || target.isBlank()) {
            target = address.localBase() + "/demo/event-sink";
        }
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = Ids.hex(16);
        String signContent = event.getEventId() + "\n" + event.getEventType() + "\n" + timestamp + "\n" + event.getPayload();
        String signature = com.graddu.rilapay.common.Crypto.hmacSha256Base64(
                properties.getSecurity().getEventSecret(), signContent);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(target))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header("X-Event-Id", event.getEventId())
                    .header("X-Event-Type", event.getEventType())
                    .header("X-Event-Timestamp", timestamp)
                    .header("X-Event-Nonce", nonce)
                    .header("X-Event-Key-Id", properties.getSecurity().getEventKeyId())
                    .header("X-Event-Signature", signature)
                    .POST(HttpRequest.BodyPublishers.ofString(event.getPayload(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 == 2) {
                event.setStatus(OutboxStatus.PUSHED);
                event.setPushedAt(Instant.now());
                event.setAttempts(event.getAttempts() + 1);
                outboxRepository.save(event);
                log.info("事件投递成功 {} -> {} status={}", event.getEventType(), target, response.statusCode());
                return;
            }
            retry(event, "HTTP " + response.statusCode() + " " + response.body());
        } catch (Exception e) {
            retry(event, e.getMessage());
        }
    }

    private void retry(OutboxEvent event, String error) {
        int attempts = event.getAttempts() + 1;
        event.setAttempts(attempts);
        event.setLastError(error == null ? "unknown" : error.substring(0, Math.min(500, error.length())));
        if (attempts >= properties.getEvent().getMaxAttempts()) {
            event.setStatus(OutboxStatus.DEAD);
            log.error("事件进入死信 eventType={} eventId={} error={}",
                    event.getEventType(), event.getEventId(), error);
        } else {
            List<Long> delays = retryDelays();
            long delay = delays.get(Math.min(attempts - 1, delays.size() - 1));
            event.setNextRetryAt(Instant.now().plusSeconds(delay));
            log.warn("事件投递失败，{} 秒后重试（第 {} 次）: {}", delay, attempts, error);
        }
        outboxRepository.save(event);
    }

    private List<Long> retryDelays() {
        List<Long> delays = new ArrayList<>();
        for (String part : properties.getEvent().getRetryDelaySeconds().split(",")) {
            try {
                delays.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException ignored) {
                // 忽略非法配置项
            }
        }
        if (delays.isEmpty()) {
            delays.add(10L);
        }
        return delays;
    }

    public List<OutboxEvent> recent() {
        return outboxRepository.findTop50ByOrderByOccurredAtDesc();
    }

    /** 供测试与演示：立即投递一次（不等调度）。 */
    public void dispatchNow() {
        dispatch();
    }
}
