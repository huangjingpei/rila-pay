package com.graddu.rilapay.common;

/**
 * 统一错误码（与 01 文档 §2.5.6 / 02 文档 §1.8 完全一致，语义不得改动）。
 */
public enum ApiCode {

    SUCCESS("0", "OK", 200, false),

    PARAM_INVALID("10001", "参数缺失或非法", 400, false),
    AMOUNT_INVALID("10002", "金额非法", 400, false),
    TRADE_NO_INVALID("10003", "订单号非法", 400, false),
    SCENE_MISMATCH("10004", "场景与端不匹配", 400, false),

    ORDER_NOT_FOUND("20001", "订单不存在", 200, false),
    STATUS_NOT_ALLOWED("20002", "当前状态不允许该操作", 200, false),
    ORDER_CLOSED("20003", "订单已关闭", 200, false),
    ORDER_PAID("20004", "订单已支付", 200, false),
    AMOUNT_MISMATCH("20005", "金额与订单不符", 200, false),
    REFUND_EXCEED("20006", "退款金额超限", 200, false),
    ORDER_EXPIRED("20007", "订单已过期", 200, false),

    CHANNEL_FAILED("30001", "渠道返回失败", 200, true),
    CHANNEL_SIGN_ERROR("30002", "渠道签名/证书错误", 200, false),
    CHANNEL_TIMEOUT("30003", "渠道超时，结果未知", 200, true),
    CHANNEL_NOT_OPENED("30004", "渠道未开通该产品", 200, false),
    OPEN_ID_INVALID("30005", "用户标识无效", 200, false),

    UNAUTHORIZED("40001", "无权限", 401, false),
    RISK_REJECTED("40002", "触发风控/限额", 200, false),
    RATE_LIMITED("40003", "请求过于频繁", 429, true),

    SYSTEM_ERROR("50001", "系统内部错误", 500, true),
    DEPENDENCY_UNAVAILABLE("50002", "依赖不可用", 503, true),
    PROCESSING("50003", "请求处理中", 200, true),

    BILL_NOT_READY("60001", "对账文件缺失", 200, true),
    RECON_FAILED("60002", "对账任务失败", 200, true);

    private final String code;
    private final String message;
    private final int httpStatus;
    private final boolean retryable;

    ApiCode(String code, String message, int httpStatus, boolean retryable) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public boolean retryable() {
        return retryable;
    }
}
