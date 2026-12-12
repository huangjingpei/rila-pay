package com.graddu.rilapay.demo;

import com.graddu.rilapay.channel.mock.MockLedger;
import com.graddu.rilapay.channel.mock.MockPlatform;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.ChannelRegistry;
import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.service.PaymentService;
import com.google.gson.JsonObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 模拟收银台后端：直接驱动 mock 渠道侧账本，并按平台真实报文格式回调本系统。
 * 只在 MOCK 模式可用；真实模式调用会明确报错，不会伪造成功。
 */
@Slf4j
@RestController
@RequestMapping("/mock")
public class MockCashierController {

    private final MockLedger ledger;
    private final MockPlatform platform;
    private final ChannelRegistry channelRegistry;
    private final PaymentService paymentService;

    public MockCashierController(MockLedger ledger, MockPlatform platform, ChannelRegistry channelRegistry,
                                 PaymentService paymentService) {
        this.ledger = ledger;
        this.platform = platform;
        this.channelRegistry = channelRegistry;
        this.paymentService = paymentService;
    }

    @GetMapping("/order")
    public Map<String, Object> order(@RequestParam Channel channel, @RequestParam String outTradeNo) {
        requireMock(channel);
        PaymentOrder order = paymentService.requireOrder(outTradeNo);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("outTradeNo", order.getOutTradeNo());
        result.put("channel", order.getChannel().name());
        result.put("scene", order.getScene().name());
        result.put("amount", order.getAmount());
        result.put("subject", order.getSubject());
        result.put("status", order.getStatus().name());
        result.put("returnUrl", order.getReturnUrl());
        result.put("mode", channelRegistry.modeOf(channel).name());
        ledger.find(channel, outTradeNo).ifPresent(entry -> result.put("channelSideStatus", entry.status));
        return result;
    }

    @PostMapping("/action")
    public Map<String, Object> action(@RequestBody Map<String, String> body) {
        Channel channel = Channel.valueOf(body.get("channel"));
        String outTradeNo = body.get("outTradeNo");
        String action = body.getOrDefault("action", "PAY_SUCCESS");
        requireMock(channel);

        MockLedger.Entry entry = ledger.ensure(channel, outTradeNo,
                body.getOrDefault("scene", "NATIVE"), parseAmount(body.get("amount")));
        int notifySent = 0;
        String message;
        switch (action) {
            case "PAY_SUCCESS" -> {
                markPaid(entry);
                notifyPayment(channel, entry);
                notifySent = 1;
                message = "已模拟支付成功并投递回调";
            }
            case "PAY_SUCCESS_NO_NOTIFY" -> {
                markPaid(entry);
                message = "已模拟支付成功，但故意不投递回调（用于演示掉单/对账差异）";
            }
            case "PAY_SUCCESS_DUPLICATE" -> {
                markPaid(entry);
                for (int i = 0; i < 3; i++) {
                    notifyPayment(channel, entry);
                }
                notifySent = 3;
                message = "已连续投递 3 次相同回调（验证幂等）";
            }
            case "PAY_SUCCESS_AFTER_CLOSE" -> {
                markPaid(entry);
                notifyPayment(channel, entry);
                notifySent = 1;
                message = "已模拟关单后到账的成功回调（应产生 payment.abnormal）";
            }
            case "PAY_FAIL" -> {
                ledger.markClosed(entry);
                message = "已模拟用户放弃支付（渠道侧关单，不发送回调）";
            }
            case "CLOSE" -> {
                ledger.markClosed(entry);
                try {
                    paymentService.close(outTradeNo, "USER_CANCEL", null);
                    message = "已关闭本地订单";
                } catch (ApiException e) {
                    message = "本地关单未完成：" + e.getMessage();
                }
            }
            default -> throw new ApiException(ApiCode.PARAM_INVALID, "未知操作: " + action);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", "0");
        result.put("action", action);
        result.put("message", message);
        result.put("notifySent", notifySent);
        result.put("channelSideStatus", entry.status);
        return result;
    }

    @PostMapping("/refund-fail")
    public Map<String, Object> refundFail(@RequestParam Channel channel) {
        requireMock(channel);
        channelRegistry.mockAdapter(channel).ifPresent(adapter -> adapter.setFailNextRefund(true));
        return Map.of("code", "0", "message", "下一次退款将模拟渠道失败");
    }

    private void markPaid(MockLedger.Entry entry) {
        if (!"SUCCESS".equals(entry.status) && !"REFUND".equals(entry.status)) {
            ledger.markPaid(entry, Instant.now());
        }
    }

    private void notifyPayment(Channel channel, MockLedger.Entry entry) {
        if (channel == Channel.WECHAT) {
            JsonObject plain = new JsonObject();
            plain.addProperty("mchid", MockPlatform.WECHAT_MCH_ID);
            plain.addProperty("appid", MockPlatform.WECHAT_APP_ID);
            plain.addProperty("out_trade_no", entry.outTradeNo);
            plain.addProperty("transaction_id", entry.channelTradeNo);
            plain.addProperty("trade_type", entry.scene);
            plain.addProperty("trade_state", "SUCCESS");
            plain.addProperty("trade_state_desc", "支付成功");
            plain.addProperty("bank_type", "OTHERS");
            plain.addProperty("success_time", Times.iso(entry.paidAt));
            JsonObject amount = new JsonObject();
            amount.addProperty("total", entry.amount);
            amount.addProperty("payer_total", entry.amount);
            amount.addProperty("currency", "CNY");
            amount.addProperty("payer_currency", "CNY");
            plain.add("amount", amount);
            JsonObject payer = new JsonObject();
            payer.addProperty("openid", "mock_openid_" + Math.abs(entry.outTradeNo.hashCode()));
            plain.add("payer", payer);
            JsonObject event = platform.buildWechatEvent(plain, "TRANSACTION.SUCCESS",
                    "MOCK-EVT-PAY-" + entry.outTradeNo);
            platform.deliverWechatEvent(event);
            return;
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("app_id", MockPlatform.ALIPAY_APP_ID);
        params.put("seller_id", MockPlatform.ALIPAY_SELLER_ID);
        params.put("out_trade_no", entry.outTradeNo);
        params.put("trade_no", entry.channelTradeNo);
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", platform.yuan(entry.amount));
        params.put("receipt_amount", platform.yuan(entry.amount));
        params.put("buyer_logon_id", "mock***@sandbox.com");
        params.put("gmt_payment", platform.alipayTime(entry.paidAt));
        params.put("notify_id", "MOCK-NOTIFY-PAY-" + entry.outTradeNo);
        params.put("notify_time", platform.alipayTime(entry.paidAt));
        params.put("notify_type", "trade_status_sync");
        params.put("charset", "utf-8");
        params.put("version", "1.0");
        platform.deliverAlipayNotify(params);
    }

    private void requireMock(Channel channel) {
        if (channelRegistry.modeOf(channel) != com.graddu.rilapay.domain.enums.ChannelMode.MOCK) {
            throw new ApiException(ApiCode.STATUS_NOT_ALLOWED, "渠道 " + channel + " 当前为真实模式，模拟收银台不可用");
        }
    }

    private long parseAmount(String amount) {
        try {
            return amount == null ? 1L : Long.parseLong(amount);
        } catch (NumberFormatException e) {
            return 1L;
        }
    }

    @GetMapping("/refunds")
    public List<MockLedger.Refund> refunds(@RequestParam Channel channel, @RequestParam String outTradeNo) {
        Optional<MockLedger.Entry> entry = ledger.find(channel, outTradeNo);
        return entry.map(value -> List.copyOf(value.refunds)).orElseGet(List::of);
    }
}
