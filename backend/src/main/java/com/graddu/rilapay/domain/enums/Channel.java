package com.graddu.rilapay.domain.enums;

public enum Channel {
    WECHAT("微信支付"),
    ALIPAY("支付宝");

    private final String label;

    Channel(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
