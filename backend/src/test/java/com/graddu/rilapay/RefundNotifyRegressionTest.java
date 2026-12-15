package com.graddu.rilapay;

import com.graddu.rilapay.channel.model.NotifyResult;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.entity.RefundOrder;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.enums.EventType;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.enums.Scene;
import com.graddu.rilapay.domain.repository.PaymentOrderRepository;
import com.graddu.rilapay.domain.repository.RefundOrderRepository;
import com.graddu.rilapay.domain.service.RefundService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 退款回调幂等与累计金额口径回归测试（P0）。
 *
 * 多笔部分退款场景：订单 0.10 元，退 2 笔各 0.05。第 2 笔回调携带的 refund_fee 是
 * 累计 0.10，而本地第 2 笔退款单金额只有 0.05。修复前会先做金额比对抛 AMOUNT_MISMATCH，
 * 且已 SUCCESS 的退款单收到重复累计回调也会再次抛异常、重试到 DEAD。
 */
@SpringBootTest(properties = {
        "rilapay.channel-mode=mock",
        "rilapay.compensation.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:refund-notify-test;DB_CLOSE_DELAY=-1;MODE=MySQL",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class RefundNotifyRegressionTest {

    @Autowired
    RefundService refundService;

    @Autowired
    PaymentOrderRepository paymentRepository;

    @Autowired
    RefundOrderRepository refundRepository;

    private String tradeNo;

    @BeforeEach
    void setUp() {
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        tradeNo = "RT" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        PaymentOrder order = new PaymentOrder();
        order.setOutTradeNo(tradeNo);
        order.setChannel(Channel.ALIPAY);
        order.setChannelMode(ChannelMode.SANDBOX);
        order.setScene(Scene.APP);
        order.setStatus(PaymentStatus.PAID);
        order.setAmount(10L);
        order.setPaidAmount(10L);
        order.setRefundedAmount(0L);
        order.setCurrency("CNY");
        order.setSubject("退款回调回归");
        order.setCreatedAt(Instant.now());
        order.setPaidAt(Instant.now());
        paymentRepository.saveAndFlush(order);
    }

    private RefundOrder refund(String outRefundNo, long amountFen, RefundStatus status) {
        RefundOrder r = new RefundOrder();
        r.setOutRefundNo(outRefundNo);
        r.setOutTradeNo(tradeNo);
        r.setChannel(Channel.ALIPAY);
        r.setStatus(status);
        r.setRefundAmount(amountFen);
        r.setTotalAmount(10L);
        r.setCreatedAt(Instant.now());
        r.setAttemptCount(1);
        r.setLastAttemptAt(Instant.now());
        return refundRepository.saveAndFlush(r);
    }

    private NotifyResult refundNotify(String outRefundNo, long refundAmount, long totalAmount) {
        return new NotifyResult(
                "EVT-" + UUID.randomUUID().toString().substring(0, 8),
                "TRADE_SUCCESS", EventType.REFUND_SUCCEEDED,
                tradeNo, outRefundNo, "ALI-TRADE-1", null,
                totalAmount, refundAmount, Instant.now(),
                null, null, "TRADE_SUCCESS", "{}"
        );
    }

    @Test
    void successRefund_ignoresDuplicateCumulativeCallback() {
        // 第 1 笔 0.05 已 SUCCESS；收到携带累计 0.10 的重复回调，幂等短路必须直接忽略，不抛 AMOUNT_MISMATCH。
        String refundNo = "RF" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        refund(refundNo, 5L, RefundStatus.SUCCESS);

        assertThatCode(() -> refundService.applyRefundNotify(refundNotify(refundNo, 10L, 10L)))
                .doesNotThrowAnyException();
        assertThat(refundRepository.findByOutRefundNo(refundNo).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCESS);
    }

    @Test
    void secondPartialRefund_cumulativeAmountAcceptedWhenConsistent() {
        // 第 1 笔 SUCCESS 0.05；第 2 笔 APPLIED 0.05，回调携带累计 0.10
        // → settled(5) + 本笔(5) = 10 == 回调累计(10)，应放行并置 SUCCESS。
        String r1 = "RA" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        String r2 = "RB" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        refund(r1, 5L, RefundStatus.SUCCESS);
        refund(r2, 5L, RefundStatus.APPLIED);

        assertThatCode(() -> refundService.applyRefundNotify(refundNotify(r2, 10L, 10L)))
                .doesNotThrowAnyException();
        assertThat(refundRepository.findByOutRefundNo(r2).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCESS);
    }

    @Test
    void secondPartialRefundWhenProcessing_cumulativeAmountAccepted() {
        // 第 1 笔 SUCCESS 0.05；第 2 笔 PROCESSING 0.05（已含在汇总里），回调携带累计 0.10
        // → 排除本笔后的已退(5) + 本笔(5) = 10 == 回调累计(10)，应放行并置 SUCCESS。
        String r1 = "RP" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        String r2 = "RQ" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        refund(r1, 5L, RefundStatus.SUCCESS);
        refund(r2, 5L, RefundStatus.PROCESSING);

        assertThatCode(() -> refundService.applyRefundNotify(refundNotify(r2, 10L, 10L)))
                .doesNotThrowAnyException();
        assertThat(refundRepository.findByOutRefundNo(r2).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCESS);
    }

    @Test
    void mismatchedAmount_stillRejected() {
        // 真正的金额篡改（回调 0.08 既不等于本笔 0.05，也不等于累计 0.10）必须拒绝。
        String r1 = "RC" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        String r2 = "RD" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        refund(r1, 5L, RefundStatus.SUCCESS);
        refund(r2, 5L, RefundStatus.APPLIED);

        assertThatThrownBy(() -> refundService.applyRefundNotify(refundNotify(r2, 8L, 10L)))
                .isInstanceOf(ApiException.class);
        assertThat(refundRepository.findByOutRefundNo(r2).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.APPLIED);
    }

    @Test
    void exactPerRefundAmount_accepted() {
        // 正常单笔金额匹配：回调携带本笔 0.05，直接放行。
        String r1 = "RE" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        refund(r1, 5L, RefundStatus.APPLIED);

        assertThatCode(() -> refundService.applyRefundNotify(refundNotify(r1, 5L, 10L)))
                .doesNotThrowAnyException();
        assertThat(refundRepository.findByOutRefundNo(r1).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCESS);
    }
}
