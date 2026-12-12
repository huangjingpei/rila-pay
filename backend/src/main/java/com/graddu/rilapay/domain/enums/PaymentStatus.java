package com.graddu.rilapay.domain.enums;

/**
 * 支付单状态机（01 §1.5 / 02 §2.5.5），只允许单向迁移，不设 PARTIAL_REFUNDED。
 * 迁移约束由各 casXxx 的 where status in (...) 集合表达，不在此处维护第二份迁移表。
 */
public enum PaymentStatus {
    INIT,
    PAYING,
    PAID,
    CLOSED,
    REFUNDING,
    REFUNDED;

    public boolean isTerminal() {
        return this == CLOSED || this == REFUNDED;
    }
}
