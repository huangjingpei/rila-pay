package com.graddu.rilapay.domain.enums;

/**
 * 渠道运行模式。MOCK = 模拟渠道（无真实资金），REAL = 真实渠道（官方 SDK 直连）。
 */
public enum ChannelMode {
    MOCK,
    REAL
}
