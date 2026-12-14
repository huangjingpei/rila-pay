package com.graddu.rilapay.domain.enums;

/**
 * 渠道运行模式。
 *
 * <ul>
 *   <li>{@link #MOCK} 模拟渠道：不出网，本地假收银台，无真实资金，也无官方接口调用。</li>
 *   <li>{@link #SANDBOX} 官方沙箱：走渠道官方沙箱网关（支付宝 openapi-sandbox.dl.alipaydev.com），
 *       接口、签名、回调全链路真实，但**资金是虚拟的**，不进入企业对公账户。</li>
 *   <li>{@link #REAL} 真实渠道：走生产网关，产生真实资金。</li>
 * </ul>
 *
 * 沙箱必须与 REAL 区分开：否则沙箱里付了 0.1 元，会被误判成「已收款成功」。
 */
public enum ChannelMode {
    MOCK,
    SANDBOX,
    REAL;

    /** 是否真的产生资金（进对公账户）。只有 REAL 为真。 */
    public boolean producesRealMoney() {
        return this == REAL;
    }

    /** 是否为非真实资金（模拟或沙箱）。 */
    public boolean isSimulated() {
        return this != REAL;
    }

    /** 面向日志/文档的中文说明。 */
    public String label() {
        return switch (this) {
            case MOCK -> "模拟渠道（不发官方请求，不产生真实资金）";
            case SANDBOX -> "官方沙箱（接口真实，资金虚拟，不进对公账户）";
            case REAL -> "真实渠道（产生真实资金）";
        };
    }
}
