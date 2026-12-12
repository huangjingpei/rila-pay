package com.graddu.rilapay.domain.enums;

public enum RefundStatus {
    APPLIED,
    PROCESSING,
    SUCCESS,
    FAIL,
    CLOSED;

    public boolean isFinal() {
        return this == SUCCESS || this == FAIL || this == CLOSED;
    }
}
