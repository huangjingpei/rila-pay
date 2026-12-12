package com.graddu.rilapay.common;

/**
 * 每请求的 requestId / traceId 上下文（由 RequestContextFilter 写入并清理）。
 */
public final class RequestContext {

    private static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> TRACE_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> CHANNEL_MODE = new ThreadLocal<>();

    private RequestContext() {
    }

    public static void set(String requestId, String traceId, String channelMode) {
        REQUEST_ID.set(requestId);
        TRACE_ID.set(traceId);
        CHANNEL_MODE.set(channelMode);
    }

    public static String requestId() {
        String value = REQUEST_ID.get();
        return value == null ? Ids.requestId() : value;
    }

    public static String traceId() {
        String value = TRACE_ID.get();
        return value == null ? Ids.traceId() : value;
    }

    public static String channelMode() {
        return CHANNEL_MODE.get();
    }

    public static void clear() {
        REQUEST_ID.remove();
        TRACE_ID.remove();
        CHANNEL_MODE.remove();
    }
}
