package com.graddu.rilapay.demo;

import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Crypto;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.config.RilapayProperties;
import com.google.gson.JsonObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 演示用「业务方事件接收端」：校验 HMAC 签名、按 eventId 去重、检测乱序，
 * 用来证明事件投递链路（签名、去重、顺序）真实生效。
 */
@Slf4j
@Component
public class EventSinkStore {

    public record ReceivedEvent(String eventId, String eventType, String outTradeNo, long sequence,
                                boolean duplicate, boolean outOfOrder, String receivedAt, String body) {
    }

    private final RilapayProperties properties;
    private final List<ReceivedEvent> events = new ArrayList<>();
    private final Set<String> eventIds = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> lastSequence = new ConcurrentHashMap<>();
    private final AtomicLong received = new AtomicLong();
    private final AtomicLong duplicates = new AtomicLong();
    private final AtomicLong outOfOrder = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();

    public EventSinkStore(RilapayProperties properties) {
        this.properties = properties;
    }

    public synchronized Map<String, Object> accept(Map<String, String> headers, String body) {
        String eventId = headers.get("X-Event-Id");
        String eventType = headers.get("X-Event-Type");
        String timestamp = headers.get("X-Event-Timestamp");
        String signature = headers.get("X-Event-Signature");
        if (eventId == null || eventType == null || timestamp == null || signature == null) {
            rejected.incrementAndGet();
            throw new ApiException(ApiCode.UNAUTHORIZED, "缺少事件签名头");
        }
        String content = eventId + "\n" + eventType + "\n" + timestamp + "\n" + body;
        String expected = Crypto.hmacSha256Base64(properties.getSecurity().getEventSecret(), content);
        if (!expected.equals(signature)) {
            rejected.incrementAndGet();
            throw new ApiException(ApiCode.UNAUTHORIZED, "事件验签失败");
        }

        JsonObject payload;
        try {
            payload = Json.parseObject(body);
        } catch (Exception e) {
            rejected.incrementAndGet();
            throw new ApiException(ApiCode.PARAM_INVALID, "事件体非法 JSON");
        }
        String outTradeNo = payload.has("outTradeNo") ? payload.get("outTradeNo").getAsString() : "";
        long sequence = payload.has("sequence") ? payload.get("sequence").getAsLong() : 0L;
        boolean duplicate = !eventIds.add(eventId);
        boolean outOfOrderFlag = false;
        if (!duplicate && sequence > 0) {
            Long previous = lastSequence.get(outTradeNo);
            if (previous != null && sequence <= previous) {
                outOfOrderFlag = true;
                outOfOrder.incrementAndGet();
            }
            lastSequence.merge(outTradeNo, sequence, Math::max);
        }
        received.incrementAndGet();
        if (duplicate) {
            duplicates.incrementAndGet();
        }
        events.add(new ReceivedEvent(eventId, eventType, outTradeNo, sequence, duplicate, outOfOrderFlag,
                Instant.now().toString(), body));
        while (events.size() > 500) {
            events.remove(0);
        }
        log.info("[EVENT-SINK] 收到事件 {} outTradeNo={} seq={} duplicate={}", eventType, outTradeNo, sequence, duplicate);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", "0");
        result.put("message", duplicate ? "duplicate ignored" : "ok");
        return result;
    }

    public synchronized List<ReceivedEvent> list() {
        return List.copyOf(events);
    }

    public Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("received", received.get());
        stats.put("duplicates", duplicates.get());
        stats.put("outOfOrder", outOfOrder.get());
        stats.put("rejected", rejected.get());
        stats.put("distinctEvents", eventIds.size());
        return stats;
    }
}
