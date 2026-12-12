package com.graddu.rilapay.channel.mock;

import com.graddu.rilapay.domain.enums.Channel;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.graddu.rilapay.common.Times;

/**
 * mock 渠道自身的账本（站在「渠道侧」记录成功支付与退款），用于：
 * 1) 模拟查单；2) 生成模拟账单供对账比对；3) 演示「渠道有、本地无」的差异。
 */
@Component
public class MockLedger {

    public static final class Entry {
        public final Channel channel;
        public final String outTradeNo;
        public final String scene;
        public final long amount;
        public volatile long refundedAmount;
        public volatile String channelTradeNo;
        public volatile String status;
        public volatile Instant createdAt;
        public volatile Instant paidAt;
        public final List<Refund> refunds = new ArrayList<>();

        public Entry(Channel channel, String outTradeNo, String scene, long amount) {
            this.channel = channel;
            this.outTradeNo = outTradeNo;
            this.scene = scene;
            this.amount = amount;
            this.status = "NOTPAY";
            this.createdAt = Instant.now();
        }
    }

    public record Refund(String outRefundNo, String channelRefundNo, long amount, String status, Instant refundedAt) {
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    private String key(Channel channel, String outTradeNo) {
        return channel.name() + "|" + outTradeNo;
    }

    public Entry ensure(Channel channel, String outTradeNo, String scene, long amount) {
        return entries.computeIfAbsent(key(channel, outTradeNo),
                k -> new Entry(channel, outTradeNo, scene, amount));
    }

    public Optional<Entry> find(Channel channel, String outTradeNo) {
        return Optional.ofNullable(entries.get(key(channel, outTradeNo)));
    }

    public void markPaid(Entry entry, Instant paidAt) {
        entry.paidAt = paidAt;
        entry.channelTradeNo = "MOCKTRADE" + Math.abs(entry.outTradeNo.hashCode()) + System.nanoTime() % 100000;
        entry.status = "SUCCESS";
    }

    public void markClosed(Entry entry) {
        entry.status = "CLOSED";
    }

    public Refund addRefund(Entry entry, String outRefundNo, long amount, String status) {
        Refund refund = new Refund(outRefundNo, "MOCKREFUND" + Math.abs(outRefundNo.hashCode()), amount, status, Instant.now());
        synchronized (entry) {
            entry.refunds.add(refund);
            if ("SUCCESS".equals(status)) {
                entry.refundedAmount += amount;
                entry.status = entry.refundedAmount >= entry.amount ? "REFUND" : "SUCCESS";
            }
        }
        return refund;
    }

    public void finishRefund(Entry entry, String outRefundNo, String status) {
        synchronized (entry) {
            for (int i = 0; i < entry.refunds.size(); i++) {
                Refund r = entry.refunds.get(i);
                if (r.outRefundNo().equals(outRefundNo)) {
                    entry.refunds.set(i, new Refund(r.outRefundNo(), r.channelRefundNo(), r.amount(), status, Instant.now()));
                    if ("SUCCESS".equals(status)) {
                        entry.refundedAmount += r.amount();
                        entry.status = entry.refundedAmount >= entry.amount ? "REFUND" : "SUCCESS";
                    }
                    return;
                }
            }
        }
    }

    public Optional<Refund> findRefund(Entry entry, String outRefundNo) {
        synchronized (entry) {
            return entry.refunds.stream().filter(r -> r.outRefundNo().equals(outRefundNo)).findFirst();
        }
    }

    /** 某账期内（按支付时间）渠道侧成功交易，用于生成模拟账单。 */
    public List<Entry> paidOn(Channel channel, LocalDate date) {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries.values()) {
            if (entry.channel == channel && entry.paidAt != null && date.equals(Times.localDate(entry.paidAt))) {
                result.add(entry);
            }
        }
        result.sort((a, b) -> a.paidAt.compareTo(b.paidAt));
        return result;
    }

    public List<Entry> all(Channel channel) {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries.values()) {
            if (entry.channel == channel) {
                result.add(entry);
            }
        }
        result.sort((a, b) -> b.createdAt.compareTo(a.createdAt));
        return result;
    }

    public void clear() {
        entries.clear();
    }
}
