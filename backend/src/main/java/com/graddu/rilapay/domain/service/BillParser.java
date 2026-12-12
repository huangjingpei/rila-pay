package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.domain.enums.Channel;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 渠道账单解析：微信交易账单（CSV，含汇总行）与支付宝业务明细（ZIP 内 CSV，含 # 注释行）。
 * 金额一律换算成「分」，与本地口径一致。
 */
public final class BillParser {

    /**
     * 账单记录。{@code refundDetails} 为「退款单号 → 退款金额（分）」，用于退款逐笔比对；
     * 部分渠道/账单类型不提供退款单号时为空，此时退回订单级聚合口径比对。
     */
    public record BillRecord(String outTradeNo, String channelTradeNo, long amount, long refundAmount,
                             String status, Map<String, Long> refundDetails) {

        public BillRecord(String outTradeNo, String channelTradeNo, long amount, long refundAmount, String status) {
            this(outTradeNo, channelTradeNo, amount, refundAmount, status, Map.of());
        }
    }

    private BillParser() {
    }

    public static List<BillRecord> parse(Channel channel, String text) {
        List<BillRecord> result = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        Map<String, long[]> refunds = new LinkedHashMap<>();
        Map<String, Map<String, Long>> refundDetails = new LinkedHashMap<>();
        Map<String, BillRecord> records = new LinkedHashMap<>();
        List<String> headers = null;
        Map<String, Integer> index = null;

        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#")) {
                continue;
            }
            if (headers == null) {
                if (channel == Channel.WECHAT ? line.startsWith("交易时间") : line.contains("商户订单号")) {
                    headers = splitCsv(line);
                    index = new LinkedHashMap<>();
                    for (int i = 0; i < headers.size(); i++) {
                        index.put(headers.get(i).trim(), i);
                    }
                }
                continue;
            }
            if (channel == Channel.WECHAT && line.startsWith("总交易单数")) {
                break;
            }
            List<String> cols = splitCsv(line);
            if (cols.size() < 3) {
                continue;
            }
            String outTradeNo = get(cols, index, "商户订单号");
            if (outTradeNo == null || outTradeNo.isBlank()) {
                continue;
            }
            if (channel == Channel.WECHAT) {
                String status = get(cols, index, "交易状态");
                String tradeNo = get(cols, index, "微信订单号");
                long amount = yuanToCents(firstNonBlank(get(cols, index, "订单金额"),
                        get(cols, index, "应结订单金额")));
                long refund = yuanToCents(get(cols, index, "退款金额"));
                String refundNo = get(cols, index, "商户退款单号");
                if (refund > 0 && refundNo != null && !refundNo.isBlank()) {
                    refundDetails.computeIfAbsent(outTradeNo, k -> new LinkedHashMap<>())
                            .merge(refundNo.trim(), refund, Long::sum);
                }
                BillRecord existing = records.get(outTradeNo);
                if (existing == null) {
                    records.put(outTradeNo, new BillRecord(outTradeNo, tradeNo, amount, refund,
                            status == null ? "UNKNOWN" : status));
                } else {
                    records.put(outTradeNo, new BillRecord(outTradeNo, tradeNo, existing.amount() + amount,
                            existing.refundAmount() + refund, existing.status()));
                }
            } else {
                String businessType = get(cols, index, "业务类型");
                String tradeNo = get(cols, index, "支付宝交易号");
                long amount = yuanToCents(get(cols, index, "订单金额（元）"));
                boolean refundRow = businessType != null && businessType.contains("退款");
                if (refundRow) {
                    long abs = Math.abs(amount);
                    refunds.computeIfAbsent(outTradeNo, k -> new long[]{0L})[0] += abs;
                    String refundNo = get(cols, index, "退款批次号/请求号");
                    if (refundNo != null && !refundNo.isBlank() && abs > 0) {
                        refundDetails.computeIfAbsent(outTradeNo, k -> new LinkedHashMap<>())
                                .merge(refundNo.trim(), abs, Long::sum);
                    }
                } else {
                    records.put(outTradeNo, new BillRecord(outTradeNo, tradeNo, amount, 0L, "SUCCESS"));
                }
            }
        }

        for (BillRecord record : records.values()) {
            long refund = channel == Channel.WECHAT
                    ? record.refundAmount() : refunds.getOrDefault(record.outTradeNo(), new long[]{0L})[0];
            Map<String, Long> details = refundDetails.getOrDefault(record.outTradeNo(), Map.of());
            result.add(new BillRecord(record.outTradeNo(), record.channelTradeNo(), record.amount(), refund,
                    record.status(), Map.copyOf(details)));
        }
        return result;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    private static String get(List<String> cols, Map<String, Integer> index, String name) {
        Integer i = index.get(name);
        if (i == null || i >= cols.size()) {
            return null;
        }
        return cols.get(i).trim();
    }

    static long yuanToCents(String yuan) {
        if (yuan == null || yuan.isBlank()) {
            return 0L;
        }
        String cleaned = yuan.replace("￥", "").replace(",", "").replace("\"", "").trim();
        if (cleaned.isEmpty() || "-".equals(cleaned)) {
            return 0L;
        }
        return new BigDecimal(cleaned).movePointRight(2).longValueExact();
    }

    static List<String> splitCsv(String line) {
        List<String> cols = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                continue;
            }
            if (c == ',' && !quoted) {
                cols.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        cols.add(current.toString());
        return cols;
    }

    public static String normalizeStatus(String status) {
        return status == null ? "UNKNOWN" : status.trim().toUpperCase(Locale.ROOT);
    }
}
