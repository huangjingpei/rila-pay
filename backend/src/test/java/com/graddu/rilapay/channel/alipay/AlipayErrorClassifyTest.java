package com.graddu.rilapay.channel.alipay;

import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.common.ApiCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 支付宝错误分类回归测试。
 *
 * 背景：沙箱网关偶发 504 / HTML 错误页曾被归为普通渠道失败，连续几次即触发熔断，
 * 导致所有下单/查单直接返回 50002（依赖不可用）。这里锁定三条规则：
 * 1. 网关级瞬时错误不计入熔断（circuitRelevant=false），且不能被误判为签名错误；
 * 2. 真实网络超时仍计入熔断；
 * 3. 签名错误必须精确匹配，不能靠宽泛的 "sign" 子串。
 */
class AlipayErrorClassifyTest {

    @Test
    void gateway504_isTransientAndNotCountedForCircuit() {
        ChannelException e = AlipayAdapter.classifyException("504 Gateway Time-out", "查单");

        assertThat(e.error().code()).isEqualTo(ApiCode.CHANNEL_TIMEOUT);
        assertThat(e.error().rawCode()).isEqualTo("GATEWAY_TRANSIENT");
        assertThat(e.error().circuitRelevant()).isFalse();
    }

    @Test
    void gatewayHtmlErrorPage_isTransientAndNotSignError() {
        // 整页 HTML 里可能含 "design/signature" 等字样，旧逻辑会误判成签名错误
        String html = "<html><head><title>503 Service Unavailable</title></head>"
                + "<body>design by srv, gateway timeout</body></html>";
        ChannelException e = AlipayAdapter.classifyException(html, "下单");

        assertThat(e.error().code()).isEqualTo(ApiCode.CHANNEL_TIMEOUT);
        assertThat(e.error().rawCode()).isEqualTo("GATEWAY_TRANSIENT");
        assertThat(e.error().circuitRelevant()).isFalse();
    }

    @Test
    void plainGateway5xx_isTransient() {
        for (String raw : new String[]{"502 Bad Gateway", "500 Internal Server Error", "524"}) {
            ChannelException e = AlipayAdapter.classifyException(raw, "退款");
            assertThat(e.error().rawCode()).as(raw).isEqualTo("GATEWAY_TRANSIENT");
            assertThat(e.error().circuitRelevant()).as(raw).isFalse();
        }
    }

    @Test
    void realNetworkTimeout_stillCountsForCircuit() {
        ChannelException e = AlipayAdapter.classifyException("Read timed out", "查单");

        assertThat(e.error().code()).isEqualTo(ApiCode.CHANNEL_TIMEOUT);
        assertThat(e.error().rawCode()).isEqualTo("TIMEOUT");
        assertThat(e.error().circuitRelevant()).isTrue();
    }

    @Test
    void genuineSignError_isSignErrorAndCountsForCircuit() {
        ChannelException e = AlipayAdapter.classifyException("isv.invalid-signature: check sign error", "下单");

        assertThat(e.error().code()).isEqualTo(ApiCode.CHANNEL_SIGN_ERROR);
        assertThat(e.error().circuitRelevant()).isTrue();
    }

    @Test
    void genericTextWithSignSubstring_isNotMisclassifiedAsSignError() {
        // "assignment"/"design" 含 sign 子串，但绝不是签名错误
        ChannelException e = AlipayAdapter.classifyException("assignment of design failed", "下单");

        assertThat(e.error().code()).isEqualTo(ApiCode.CHANNEL_FAILED);
        assertThat(e.error().rawCode()).isEqualTo("UNKNOWN");
    }

    @Test
    void isGatewayTransient_doesNotMatchBusinessCodes() {
        assertThat(AlipayAdapter.isGatewayTransient("isv.invalid-parameter")).isFalse();
        assertThat(AlipayAdapter.isGatewayTransient("ACQ.TRADE_NOT_EXIST")).isFalse();
        assertThat(AlipayAdapter.isGatewayTransient(null)).isFalse();
    }
}
