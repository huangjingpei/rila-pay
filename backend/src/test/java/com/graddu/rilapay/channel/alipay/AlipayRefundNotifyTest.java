package com.graddu.rilapay.channel.alipay;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 支付宝退款回调金额映射回归测试（P0）。
 *
 * 支付宝官方字段语义（FAQ 05osvb 2.12）：
 * - send_back_fee = 本笔实际退款额；
 * - refund_fee    = 该交易累计总退款额。
 *
 * 多笔部分退款时若误把累计 refund_fee 当成本笔金额，第 2 笔起会与退款单金额不符，
 * 回调被判 AMOUNT_MISMATCH 并重试到 DEAD。这里锁定「本笔优先、累计兜底」的映射规则。
 */
class AlipayRefundNotifyTest {

    private static Map<String, String> notify(String sendBackFee, String refundFee) {
        Map<String, String> params = new LinkedHashMap<>();
        if (sendBackFee != null) {
            params.put("send_back_fee", sendBackFee);
        }
        if (refundFee != null) {
            params.put("refund_fee", refundFee);
        }
        return params;
    }

    @Test
    void singleRefund_sendBackFeeEqualsCumulative() {
        // 单笔退款：本笔 == 累计（0.10 元 = 10 分）
        assertThat(AlipayAdapter.refundAmountOf(notify("0.10", "0.10"))).isEqualTo(10L);
    }

    @Test
    void secondPartialRefund_usesSendBackFeeNotCumulative() {
        // 第 2 笔部分退款：本笔 0.05，累计已达 0.10 —— 必须取本笔 5 分，不能取累计 10 分。
        assertThat(AlipayAdapter.refundAmountOf(notify("0.05", "0.10"))).isEqualTo(5L);
    }

    @Test
    void thirdPartialRefund_usesSendBackFeeNotCumulative() {
        // 第 3 笔：本笔 0.02，累计 0.12 —— 取本笔 2 分。
        assertThat(AlipayAdapter.refundAmountOf(notify("0.02", "0.12"))).isEqualTo(2L);
    }

    @Test
    void missingSendBackFee_fallsBackToCumulative() {
        // 边沿：支付宝未回传 send_back_fee 时，回退到 refund_fee（单笔场景即等于本笔）。
        assertThat(AlipayAdapter.refundAmountOf(notify(null, "0.05"))).isEqualTo(5L);
    }

    @Test
    void blankSendBackFee_fallsBackToCumulative() {
        assertThat(AlipayAdapter.refundAmountOf(notify("  ", "0.07"))).isEqualTo(7L);
    }

    @Test
    void noRefundAmount_returnsZero() {
        assertThat(AlipayAdapter.refundAmountOf(notify(null, null))).isEqualTo(0L);
    }

    @Test
    void fractionalAmount_convertsExactly() {
        // 分转必须精确，不能出现浮点误差（0.01 元 = 1 分）。
        assertThat(AlipayAdapter.refundAmountOf(notify("0.01", "0.11"))).isEqualTo(1L);
        assertThat(AlipayAdapter.refundAmountOf(notify("1.00", "1.00"))).isEqualTo(100L);
    }
}
