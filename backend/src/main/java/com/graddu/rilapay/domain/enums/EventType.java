package com.graddu.rilapay.domain.enums;

/**
 * 标准化事件类型（02 文档 §3.2），wire 值使用「领域.动作」小写点分。
 */
public enum EventType {
    PAYMENT_SUCCEEDED("payment.succeeded"),
    PAYMENT_CLOSED("payment.closed"),
    PAYMENT_ABNORMAL("payment.abnormal"),
    REFUND_SUCCEEDED("refund.succeeded"),
    REFUND_FAILED("refund.failed"),
    RECON_COMPLETED("recon.completed"),
    CAPABILITY_CHANGED("capability.changed");

    private final String wire;

    EventType(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }
}
