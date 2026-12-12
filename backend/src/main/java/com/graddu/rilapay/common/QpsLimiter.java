package com.graddu.rilapay.common;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 固定窗口 QPS 限流器（每秒一个窗口，单实例内存计数）。
 * 取舍：不引 Redis/令牌桶依赖 —— 一期单实例足够；多实例部署时每个实例各限一份，
 * 总量 = 实例数 × 阈值，若要全局精确限流需要把计数挪到 Redis（03 §4.2 P1-5 已登记）。
 */
public final class QpsLimiter {

    private static final class Window {
        private final long second;
        private final AtomicInteger counter = new AtomicInteger();

        private Window(long second) {
            this.second = second;
        }
    }

    private final int permitsPerSecond;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public QpsLimiter(int permitsPerSecond) {
        this.permitsPerSecond = Math.max(1, permitsPerSecond);
    }

    /** 返回 false 表示该 key 在当秒已超过阈值。 */
    public boolean tryAcquire(String key) {
        long second = System.currentTimeMillis() / 1000L;
        Window window = windows.compute(key, (k, old) -> old == null || old.second != second
                ? new Window(second) : old);
        return window.counter.incrementAndGet() <= permitsPerSecond;
    }

    public int permitsPerSecond() {
        return permitsPerSecond;
    }

    /** 清理上一秒之前的窗口，避免 key 无限增长。 */
    public void evictStale() {
        long second = System.currentTimeMillis() / 1000L;
        windows.entrySet().removeIf(entry -> second - entry.getValue().second > 1);
    }

    public int trackedKeys() {
        return windows.size();
    }
}
