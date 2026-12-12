package com.graddu.rilapay.common;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 进程内指标计数（不引 actuator：一期只需要「可查询的四类看板数字」，见 03 报告 P1-11 的取舍）。
 * 多实例部署时各实例独立计数，聚合由监控侧完成；这里不做导出格式。
 */
public final class Metrics {

    /** 下单创建成功。 */
    public static final String PAYMENT_CREATED = "payment.created";
    /** 支付成功（回调或查单纠偏）。 */
    public static final String PAYMENT_SUCCEEDED = "payment.succeeded";
    /** 支付异常（关单后到账、金额/币种不符）。 */
    public static final String PAYMENT_ABNORMAL = "payment.abnormal";
    /** 关单成功。 */
    public static final String PAYMENT_CLOSED = "payment.closed";
    /** 退款单创建。 */
    public static final String REFUND_CREATED = "refund.created";
    /** 退款成功。 */
    public static final String REFUND_SUCCEEDED = "refund.succeeded";
    /** 退款失败。 */
    public static final String REFUND_FAILED = "refund.failed";
    /** 回调处理失败（会触发平台重投）。 */
    public static final String NOTIFY_FAILED = "notify.failed";
    /** 回调进入死信（超过最大处理次数）。 */
    public static final String NOTIFY_DEAD = "notify.dead";
    /** 回调被安全策略拒绝（验签/白名单）。 */
    public static final String NOTIFY_REJECTED = "notify.rejected";
    /** 对账任务完成。 */
    public static final String RECON_TASK = "recon.task";
    /** 对账差异条数（按条累加）。 */
    public static final String RECON_DIFF = "recon.diff";
    /** 被限流拒绝的请求数。 */
    public static final String RATE_LIMITED = "security.rate_limited";
    /** 重放被拒（nonce 重复 / 时间戳越界）。 */
    public static final String SECURITY_REPLAY = "security.replay";
    /** 越权被拒。 */
    public static final String SECURITY_FORBIDDEN = "security.forbidden";
    /** 渠道熔断打开的次数。 */
    public static final String CHANNEL_CIRCUIT_OPEN = "channel.circuit_open";
    /** 告警条数。 */
    public static final String ALERT_RAISED = "alert.raised";

    private static final Map<String, LongAdder> COUNTERS = new ConcurrentHashMap<>();

    private Metrics() {
    }

    public static void inc(String name) {
        add(name, 1L);
    }

    public static void add(String name, long delta) {
        COUNTERS.computeIfAbsent(name, k -> new LongAdder()).add(delta);
    }

    public static Map<String, Long> snapshot() {
        Map<String, Long> result = new TreeMap<>();
        COUNTERS.forEach((k, v) -> result.put(k, v.sum()));
        return result;
    }

    public static long value(String name) {
        LongAdder adder = COUNTERS.get(name);
        return adder == null ? 0L : adder.sum();
    }

    /** 仅用于测试间的状态隔离。 */
    public static void reset() {
        COUNTERS.clear();
    }
}
