package com.graddu.rilapay;

import com.google.gson.JsonObject;
import com.graddu.rilapay.channel.mock.MockPlatform;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.domain.entity.NotifyEventRecord;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.RefundStatus;
import com.graddu.rilapay.domain.repository.NotifyEventRecordRepository;
import com.graddu.rilapay.domain.repository.OutboxEventRepository;
import com.graddu.rilapay.domain.repository.PaymentOrderRepository;
import com.graddu.rilapay.domain.repository.RefundOrderRepository;
import com.graddu.rilapay.domain.service.NotifyService;
import com.graddu.rilapay.domain.service.RefundService;
import com.graddu.rilapay.demo.EventSinkStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 无商户密钥下的全链路验证：下单 → 回调 → 事件 → 退款 → 对账，
 * 覆盖幂等、验签、状态机、重复/乱序回调、金额篡改、掉单差异。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rilapay.channel-mode=mock",
        "rilapay.mock.notify-delay-ms=0",
        "rilapay.mock.latency-ms=0",
        "rilapay.compensation.enabled=false",
        // 集成测试里放大限流阈值，避免用例之间的请求把彼此打成 429；限流本身由 RateLimitFilterTest 覆盖
        "rilapay.limit.ip-qps=500",
        "rilapay.limit.user-qps=100",
        "spring.datasource.url=jdbc:h2:mem:rilapay-test;DB_CLOSE_DELAY=-1;MODE=MySQL",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class PaymentFlowIntegrationTest {

    @LocalServerPort
    int port;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Autowired
    MockPlatform mockPlatform;

    @Autowired
    NotifyEventRecordRepository notifyRepository;

    @Autowired
    OutboxEventRepository outboxRepository;

    @Autowired
    EventSinkStore eventSinkStore;

    @Autowired
    NotifyService notifyService;

    @Autowired
    RefundService refundService;

    @Autowired
    PaymentOrderRepository paymentRepository;

    @Autowired
    RefundOrderRepository refundRepository;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    com.graddu.rilapay.domain.repository.AlertRecordRepository alertRepository;

    @Autowired
    com.graddu.rilapay.domain.service.ReconDailyJob reconDailyJob;

    @Autowired
    com.graddu.rilapay.domain.repository.ReconTaskRepository reconTaskRepository;

    // ------------------------------------------------------------------ 全链路
    @Test
    void mockPaymentEndToEndPublishesEvent() {
        String no = orderNo("E");
        JsonObject created = createPayment(no, "WECHAT", "H5", 19900);
        assertThat(created.get("success").getAsBoolean()).isTrue();
        assertThat(created.getAsJsonObject("data").getAsJsonObject("payment")
                .get("status").getAsString()).isEqualTo("PAYING");
        assertThat(created.getAsJsonObject("data").getAsJsonObject("payment")
                .getAsJsonObject("channelParams").get("h5Url").getAsString()).contains("/mock/cashier.html");

        mockAction(no, "WECHAT", 19900, "PAY_SUCCESS");
        await(() -> "PAID".equals(orderStatus(no)), "订单应变为 PAID");
        await(() -> eventSinkStore.list().stream()
                .anyMatch(e -> e.eventType().equals("payment.succeeded") && e.outTradeNo().equals(no)),
                "应收到 payment.succeeded 事件");

        JsonObject query = api(HttpMethod.GET, "/v1/payments/" + no + "?refresh=true", null, null);
        assertThat(query.getAsJsonObject("data").get("stale").getAsBoolean()).isFalse();
        assertThat(query.getAsJsonObject("data").getAsJsonObject("payment")
                .get("paidAmount").getAsLong()).isEqualTo(19900L);
    }

    // ------------------------------------------------------------ 重复回调幂等
    @Test
    void duplicateCallbackIsIdempotent() {
        String no = orderNo("D");
        createPayment(no, "ALIPAY", "NATIVE", 500);
        mockAction(no, "ALIPAY", 500, "PAY_SUCCESS_DUPLICATE");
        await(() -> "PAID".equals(orderStatus(no)), "重复回调后订单应为 PAID");
        sleep(800);

        long notifyCount = notifyRepository.findAll().stream()
                .filter(r -> r.getChannel() == com.graddu.rilapay.domain.enums.Channel.ALIPAY)
                .filter(r -> r.getRawBody() != null && r.getRawBody().contains(no))
                .count();
        assertThat(notifyCount).as("三次重复回调只应落一条幂等记录").isEqualTo(1);
        assertThat(outboxRepository.findAll().stream()
                .filter(e -> e.getOutTradeNo().equals(no) && e.getEventType().equals("payment.succeeded"))
                .count()).isEqualTo(1);
    }

    // -------------------------------------------------- 乱序（关单后补发成功）
    @Test
    void paidAfterCloseProducesAbnormalAndKeepsClosed() {
        String no = orderNo("C");
        createPayment(no, "WECHAT", "NATIVE", 300);
        api(HttpMethod.POST, "/v1/payments/" + no + "/close", Map.of("reason", "USER_CANCEL"), null);
        mockAction(no, "WECHAT", 300, "PAY_SUCCESS_AFTER_CLOSE");
        await(() -> outboxRepository.findAll().stream()
                        .anyMatch(e -> e.getOutTradeNo().equals(no) && e.getEventType().equals("payment.abnormal")),
                "应产生 payment.abnormal 事件");
        assertThat(orderStatus(no)).isEqualTo("CLOSED");
    }

    // ------------------------------------------------------------------ 验签
    @Test
    void forgedCallbackIsRejected() throws Exception {
        String no = orderNo("F");
        createPayment(no, "WECHAT", "H5", 100);
        String body = "{\"id\":\"FORGED-" + no + "\",\"event_type\":\"TRANSACTION.SUCCESS\","
                + "\"resource_type\":\"encrypt-resource\",\"resource\":{\"algorithm\":\"AEAD_AES_256_GCM\","
                + "\"ciphertext\":\"AAAA\",\"original_type\":\"transaction\","
                + "\"associated_data\":\"transaction\",\"nonce\":\"123456789012\"}}";
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + "/v1/notify/wechat"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Wechatpay-Signature", "Zm9yZ2Vk")
                .header("Wechatpay-Timestamp", String.valueOf(Instant.now().getEpochSecond()))
                .header("Wechatpay-Nonce", "forged-nonce")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode() / 100).isNotEqualTo(2);
        assertThat(orderStatus(no)).isEqualTo("PAYING");
        assertThat(notifyRepository.findAll().stream()
                .anyMatch(r -> "REJECTED".equals(r.getProcessStatus()))).isTrue();
    }

    // ------------------------------------------------------------ 金额篡改回调
    @Test
    void amountMismatchCallbackIsRejected() {
        String no = orderNo("M");
        createPayment(no, "WECHAT", "NATIVE", 1000);
        JsonObject plain = new JsonObject();
        plain.addProperty("mchid", MockPlatform.WECHAT_MCH_ID);
        plain.addProperty("out_trade_no", no);
        plain.addProperty("transaction_id", "MOCK-MISMATCH-" + no);
        plain.addProperty("trade_state", "SUCCESS");
        plain.addProperty("success_time", com.graddu.rilapay.common.Times.iso(Instant.now()));
        JsonObject amount = new JsonObject();
        amount.addProperty("total", 1);
        amount.addProperty("payer_total", 1);
        plain.add("amount", amount);
        mockPlatform.deliverWechatEvent(mockPlatform.buildWechatEvent(plain, "TRANSACTION.SUCCESS", "EVT-AMT-" + no));

        await(() -> outboxRepository.findAll().stream()
                        .anyMatch(e -> e.getOutTradeNo().equals(no) && e.getEventType().equals("payment.abnormal")),
                "金额不符应产生 payment.abnormal");
        assertThat(orderStatus(no)).isEqualTo("PAYING");
    }

    // ------------------------------------------------------------------ 退款
    @Test
    void partialRefundsAccumulateAndIdempotentRetry() {
        String no = orderNo("R");
        createPayment(no, "WECHAT", "H5", 19900);
        mockAction(no, "WECHAT", 19900, "PAY_SUCCESS");
        await(() -> "PAID".equals(orderStatus(no)), "订单应支付成功");

        String refundNo = "RF" + no.substring(1);
        JsonObject first = api(HttpMethod.POST, "/v1/refunds", Map.of(
                "outRefundNo", refundNo, "outTradeNo", no, "refundAmount", 5000, "reason", "部分退款"), null);
        assertThat(first.get("success").getAsBoolean()).isTrue();
        await(() -> refundStatus(refundNo).equals("SUCCESS"), "退款应成功");
        assertThat(orderRefunded(no)).isEqualTo(5000L);
        assertThat(orderStatus(no)).isEqualTo("REFUNDING");

        // 同一退款单号重复提交 → 幂等返回，不新增退款单
        JsonObject again = api(HttpMethod.POST, "/v1/refunds", Map.of(
                "outRefundNo", refundNo, "outTradeNo", no, "refundAmount", 5000, "reason", "部分退款"), null);
        assertThat(again.get("success").getAsBoolean()).isTrue();
        assertThat(again.getAsJsonObject("data").getAsJsonObject("refund")
                .get("status").getAsString()).isEqualTo("SUCCESS");

        // 超退校验
        JsonObject exceed = api(HttpMethod.POST, "/v1/refunds", Map.of(
                "outRefundNo", "RFX" + no.substring(1), "outTradeNo", no, "refundAmount", 20000), null);
        assertThat(exceed.get("success").getAsBoolean()).isFalse();
        assertThat(exceed.get("code").getAsString()).isEqualTo("20006");

        String refundNo2 = "RG" + no.substring(1);
        api(HttpMethod.POST, "/v1/refunds", Map.of(
                "outRefundNo", refundNo2, "outTradeNo", no, "refundAmount", 14900, "reason", "退完"), null);
        await(() -> refundStatus(refundNo2).equals("SUCCESS"), "第二笔退款应成功");
        assertThat(orderStatus(no)).isEqualTo("REFUNDED");
        assertThat(orderRefunded(no)).isEqualTo(19900L);
    }

    // ------------------------------------------------------------------ 对账
    @Test
    void reconFindsChannelOnlyDifference() {
        String no = orderNo("L");
        createPayment(no, "WECHAT", "NATIVE", 777);
        mockAction(no, "WECHAT", 777, "PAY_SUCCESS_NO_NOTIFY");
        assertThat(orderStatus(no)).isEqualTo("PAYING");

        String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();
        JsonObject task = api(HttpMethod.POST, "/v1/recons", Map.of(
                "billDate", today, "channel", "WECHAT", "billType", "TRADE", "force", true), null);
        assertThat(task.get("success").getAsBoolean()).isTrue();
        String taskId = task.getAsJsonObject("data").get("taskId").getAsString();
        await(() -> {
            JsonObject data = api(HttpMethod.GET, "/v1/recons/" + taskId, null, null);
            return "SUCCESS".equals(data.getAsJsonObject("data").get("status").getAsString());
        }, "对账任务应完成");

        JsonObject diffs = api(HttpMethod.GET, "/v1/recons/diffs?billDate=" + today + "&channel=WECHAT", null, null);
        var list = diffs.getAsJsonObject("data").getAsJsonArray("list");
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            JsonObject d = list.get(i).getAsJsonObject();
            if (no.equals(d.get("outTradeNo").getAsString())
                    && "CHANNEL_ONLY".equals(d.get("diffType").getAsString())) {
                found = true;
            }
        }
        assertThat(found).as("应识别出渠道有、本地无的掉单差异").isTrue();
        assertThat(alertRepository.findAll().stream()
                .anyMatch(a -> "RECON_DIFF".equals(a.getAlertType())))
                .as("对账差异必须落告警（不能只打日志）").isTrue();
    }

    // -------------------------------------------------- P0-1 失败回调可重投重处理
    @Test
    void failedCallbackIsReprocessedOnRedelivery() {
        String no = orderNo("N");
        createPayment(no, "WECHAT", "NATIVE", 1000);
        String eventId = "EVT-RETRY-" + no;
        String dedupeKey = "WECHAT:" + eventId;

        // 第一次处理失败（金额不符）→ 记录 FAILED，订单保持 PAYING
        assertThat(deliverWechatNotifySync(eventId, no, 1L, "TXN-BAD-" + no)).isEqualTo("AMOUNT_MISMATCH");
        NotifyEventRecord failed = awaitNotify(dedupeKey, "FAILED");
        assertThat(failed.getAttempts()).isEqualTo(1);
        assertThat(orderStatus(no)).isEqualTo("PAYING");

        // 平台按同一 eventId 重投：必须重新处理，而不是「见过即判重」
        assertThat(deliverWechatNotifySync(eventId, no, 1000L, "TXN-" + no)).isEqualTo("OK");
        NotifyEventRecord processed = awaitNotify(dedupeKey, "PROCESSED");
        assertThat(processed.getAttempts()).isEqualTo(2);
        assertThat(orderStatus(no)).isEqualTo("PAID");
    }

    // ------------------------------------------- P0-1 失败超过阈值后置死信不再重试
    @Test
    void repeatedFailedCallbackGoesDeadAfterMaxAttempts() {
        String no = orderNo("X");
        createPayment(no, "WECHAT", "NATIVE", 500);
        String eventId = "EVT-DEAD-" + no;

        for (int i = 1; i <= 6; i++) {
            deliverWechatNotifySync(eventId, no, 1L, "TXN-DEAD-" + no);
        }
        NotifyEventRecord dead = awaitNotify("WECHAT:" + eventId, "DEAD");
        assertThat(dead.getAttempts()).isEqualTo(6);

        // 死信后再次投递直接应答成功，不再重复处理
        assertThat(deliverWechatNotifySync(eventId, no, 500L, "TXN-DEAD2-" + no)).isEqualTo("OK");
        assertThat(orderStatus(no)).isEqualTo("PAYING");
    }

    // -------------------------------------------------------- P0-1b 退款补偿纠偏
    @Test
    void stuckProcessingRefundIsReconciledByCompensation() {
        String no = orderNo("S");
        createPayment(no, "WECHAT", "H5", 19900);
        mockAction(no, "WECHAT", 19900, "PAY_SUCCESS");
        await(() -> "PAID".equals(orderStatus(no)), "订单应支付成功");

        String refundNo = "RC" + no.substring(1);
        api(HttpMethod.POST, "/v1/refunds", Map.of(
                "outRefundNo", refundNo, "outTradeNo", no, "refundAmount", 5000, "reason", "补偿测试"), null);
        await(() -> "SUCCESS".equals(refundStatus(refundNo)), "退款应成功");
        assertThat(orderRefunded(no)).isEqualTo(5000L);

        // 模拟「退款成功回调丢失」：退款单卡在 PROCESSING，支付单累计退款额也没减
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            refundRepository.fail(refundNo, RefundStatus.PROCESSING, null, null);
            paymentRepository.updateRefunded(no, 0L, PaymentStatus.REFUNDING);
        });
        assertThat(refundStatus(refundNo)).isEqualTo("PROCESSING");
        assertThat(orderRefunded(no)).isEqualTo(0L);

        // 补偿任务查单纠偏（渠道侧确实已退款成功）
        assertThat(refundService.compensate(refundNo)).isTrue();
        assertThat(refundStatus(refundNo)).isEqualTo("SUCCESS");
        assertThat(orderRefunded(no)).isEqualTo(5000L);
    }

    // ------------------------------------------------------ P0-2 并发下单不抛 5xx
    @Test
    void concurrentSameTradeNoCreatesSingleOrder() throws Exception {
        String no = orderNo("P");
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<JsonObject>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return createPayment(no, "WECHAT", "NATIVE", 300);
            }));
        }
        start.countDown();
        String channelParams = null;
        for (Future<JsonObject> future : futures) {
            JsonObject res = future.get(20, TimeUnit.SECONDS);
            assertThat(res.get("success").getAsBoolean()).as("并发下单不得返回 5xx: " + res).isTrue();
            JsonObject payment = res.getAsJsonObject("data").getAsJsonObject("payment");
            assertThat(payment.get("status").getAsString()).isEqualTo("PAYING");
            String params = payment.getAsJsonObject("channelParams").toString();
            if (channelParams == null) {
                channelParams = params;
            } else {
                assertThat(params).as("并发请求必须复用同一次预支付").isEqualTo(channelParams);
            }
        }
        pool.shutdownNow();
        assertThat(paymentRepository.findAll().stream()
                .filter(o -> no.equals(o.getOutTradeNo())).count()).isEqualTo(1);
    }

    // --------------------------------------------------- P0-3 并发退款不得超退
    @Test
    void concurrentRefundsCannotExceedPaidAmount() throws Exception {
        String no = orderNo("Z");
        createPayment(no, "WECHAT", "H5", 19900);
        mockAction(no, "WECHAT", 19900, "PAY_SUCCESS");
        await(() -> "PAID".equals(orderStatus(no)), "订单应支付成功");

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<JsonObject>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String refundNo = "RQ" + i + no.substring(2);
            futures.add(pool.submit(() -> {
                start.await();
                return api(HttpMethod.POST, "/v1/refunds", Map.of(
                        "outRefundNo", refundNo, "outTradeNo", no, "refundAmount", 10000,
                        "reason", "并发退款"), null);
            }));
        }
        start.countDown();
        int succeeded = 0;
        for (Future<JsonObject> future : futures) {
            JsonObject res = future.get(20, TimeUnit.SECONDS);
            if (res.get("success").getAsBoolean()) {
                succeeded++;
            } else {
                assertThat(res.get("code").getAsString()).isEqualTo("20006");
            }
        }
        pool.shutdownNow();
        assertThat(succeeded).as("4 笔并发退款只有 1 笔能占用额度").isEqualTo(1);
        assertThat(orderRefunded(no)).isEqualTo(10000L);
        long booked = refundRepository.findByOutTradeNo(no).stream()
                .filter(r -> r.getStatus() != RefundStatus.FAIL && r.getStatus() != RefundStatus.CLOSED)
                .mapToLong(r -> r.getRefundAmount()).sum();
        assertThat(booked).as("已受理退款总额不得超过实收").isLessThanOrEqualTo(19900L);
    }

    // ------------------------------------------------- 币种一致性（回调侧）
    @Test
    void currencyMismatchCallbackIsRejected() {
        String no = orderNo("Y");
        createPayment(no, "WECHAT", "NATIVE", 1000);

        assertThat(deliverWechatNotifySync("EVT-CCY-" + no, no, 1000L, "USD", "MOCK-CCY-" + no))
                .isEqualTo("AMOUNT_MISMATCH");
        assertThat(alertRepository.findAll().stream()
                .anyMatch(a -> "CURRENCY_MISMATCH".equals(a.getAlertType()) && no.equals(a.getOutTradeNo())))
                .as("币种不符必须落告警（不能只打日志）").isTrue();
        assertThat(orderStatus(no)).as("币种不符不得置为已支付").isEqualTo("PAYING");
    }

    // --------------------------------------------- 关单前必须先向渠道确认
    @Test
    void closeIsRefusedWhenChannelAlreadyPaid() {
        String no = orderNo("B");
        createPayment(no, "WECHAT", "NATIVE", 400);
        mockAction(no, "WECHAT", 400, "PAY_SUCCESS_NO_NOTIFY");
        JsonObject close = api(HttpMethod.POST, "/v1/payments/" + no + "/close",
                Map.of("reason", "USER_CANCEL"), null);
        assertThat(close.get("success").getAsBoolean()).as("渠道已支付时不得关单").isFalse();
        assertThat(close.get("code").getAsString()).isEqualTo("20004");
        assertThat(orderStatus(no)).as("关单被拒后应以渠道为准纠正为 PAID").isEqualTo("PAID");
        assertThat(alertRepository.findAll().stream()
                .anyMatch(a -> "CLOSE_BLOCKED_PAID".equals(a.getAlertType()) && no.equals(a.getOutTradeNo())))
                .as("关单被拒必须落告警").isTrue();
    }

    // ------------------------------------------------------ 防重放（nonce 落库）
    @Test
    void replayedNonceIsRejected() throws Exception {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        HttpResponse<String> first = rawGet("/v1/ops/metrics", timestamp, nonce);
        assertThat(first.statusCode()).isEqualTo(200);
        HttpResponse<String> replay = rawGet("/v1/ops/metrics", timestamp, nonce);
        assertThat(replay.statusCode()).isEqualTo(401);
        assertThat(Json.parseObject(replay.body()).get("code").getAsString()).isEqualTo("40001");
    }

    // ---------------------------------------------- 幂等键落库（同键不同体拒绝）
    @Test
    void idempotencyKeyReusedWithDifferentBodyIsRejected() {
        String key = "IDEM-" + UUID.randomUUID().toString().replace("-", "");
        JsonObject first = api(HttpMethod.POST, "/v1/payments",
                paymentBody(orderNo("I1"), "WECHAT", "NATIVE", 300), Map.of("Idempotency-Key", key));
        assertThat(first.get("success").getAsBoolean()).isTrue();
        JsonObject reuse = api(HttpMethod.POST, "/v1/payments",
                paymentBody(orderNo("I2"), "WECHAT", "NATIVE", 300), Map.of("Idempotency-Key", key));
        assertThat(reuse.get("success").getAsBoolean()).isFalse();
        assertThat(reuse.get("code").getAsString()).isEqualTo("10001");
    }

    // ------------------------------------------------------------ 订单归属校验
    @Test
    void crossCallerQueryIsRejected() {
        String no = orderNo("O");
        Map<String, Object> body = paymentBody(no, "WECHAT", "NATIVE", 300);
        body.put("appId", "wx-owner-app");
        assertThat(api(HttpMethod.POST, "/v1/payments", body, null).get("success").getAsBoolean()).isTrue();

        JsonObject allowed = api(HttpMethod.GET, "/v1/payments/" + no, null, Map.of("X-App-Id", "wx-owner-app"));
        assertThat(allowed.get("success").getAsBoolean()).isTrue();

        JsonObject denied = api(HttpMethod.GET, "/v1/payments/" + no, null, Map.of("X-App-Id", "wx-other-app"));
        assertThat(denied.get("success").getAsBoolean()).as("不同 appId 不得查询他人订单").isFalse();
        assertThat(denied.get("code").getAsString()).isEqualTo("40001");
        assertThat(alertRepository.findAll().stream()
                .anyMatch(a -> "ORDER_OWNERSHIP_VIOLATION".equals(a.getAlertType()) && no.equals(a.getOutTradeNo())))
                .as("越权访问必须落告警").isTrue();
    }

    // ------------------------------------------------------- 每日账务平衡校验
    @Test
    void dailyReconJobCreatesTaskForYesterday() {
        reconDailyJob.runDaily();
        String yesterday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
                .minusDays(1).toString();
        await(() -> reconTaskRepository.findAll().stream()
                        .anyMatch(t -> yesterday.equals(t.getBillDate().toString())
                                && t.getChannel() == Channel.WECHAT),
                "每日对账必须为 T-1 的每个渠道创建任务");
    }

    // ------------------------------------------------------------------ 工具
    private String base() {
        return "http://127.0.0.1:" + port;
    }

    private String orderNo(String prefix) {
        String raw = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 18);
        return raw;
    }

    private JsonObject createPayment(String no, String channel, String scene, long amount) {
        return api(HttpMethod.POST, "/v1/payments", paymentBody(no, channel, scene, amount), null);
    }

    private Map<String, Object> paymentBody(String no, String channel, String scene, long amount) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("outTradeNo", no);
        body.put("channel", channel);
        body.put("scene", scene);
        body.put("amount", amount);
        body.put("currency", "CNY");
        body.put("subject", "集成测试商品");
        if ("H5".equals(scene)) {
            body.put("clientIp", "203.0.113.10");
        }
        return body;
    }

    /** 带固定 X-Timestamp / X-Nonce 的 GET，用于验证防重放。 */
    private HttpResponse<String> rawGet(String path, String timestamp, String nonce) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-Timestamp", timestamp)
                .header("X-Nonce", nonce)
                .header("X-Request-Id", UUID.randomUUID().toString())
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void mockAction(String no, String channel, long amount, String action) {
        JsonObject result = api(HttpMethod.POST, "/mock/action", Map.of(
                "channel", channel, "outTradeNo", no, "amount", String.valueOf(amount),
                "scene", "NATIVE", "action", action), null);
        assertThat(result.get("code").getAsString()).isEqualTo("0");
    }

    private JsonObject api(HttpMethod method, String path, Map<String, Object> body, Map<String, String> extraHeaders) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base() + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-Timestamp", String.valueOf(Instant.now().getEpochSecond()))
                .header("X-Nonce", UUID.randomUUID().toString().replace("-", ""))
                .header("X-Request-Id", UUID.randomUUID().toString());
        if (extraHeaders != null) {
            extraHeaders.forEach(builder::header);
        }
        String json = body == null ? null : Json.toJson(body);
        if (method == HttpMethod.POST) {
            builder.POST(HttpRequest.BodyPublishers.ofString(json == null ? "" : json, StandardCharsets.UTF_8));
        } else {
            builder.GET();
        }
        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return Json.parseObject(response.body());
        } catch (Exception e) {
            throw new AssertionError("请求失败 " + path + ": " + e.getMessage(), e);
        }
    }

    /** 同步投递一条微信支付成功回调，直接调用编排层，避免异步投递带来的时序不确定。 */
    private String deliverWechatNotifySync(String eventId, String no, long amount, String txnId) {
        return deliverWechatNotifySync(eventId, no, amount, "CNY", txnId);
    }

    private String deliverWechatNotifySync(String eventId, String no, long amount, String currency, String txnId) {
        JsonObject plain = new JsonObject();
        plain.addProperty("mchid", MockPlatform.WECHAT_MCH_ID);
        plain.addProperty("out_trade_no", no);
        plain.addProperty("transaction_id", txnId);
        plain.addProperty("trade_state", "SUCCESS");
        plain.addProperty("success_time", Times.iso(Instant.now()));
        JsonObject amountJson = new JsonObject();
        amountJson.addProperty("total", amount);
        amountJson.addProperty("payer_total", amount);
        amountJson.addProperty("currency", currency);
        plain.add("amount", amountJson);

        String body = Json.toJson(mockPlatform.buildWechatEvent(plain, "TRANSACTION.SUCCESS", eventId));
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Wechatpay-Timestamp", timestamp);
        headers.put("Wechatpay-Nonce", nonce);
        headers.put("Wechatpay-Signature", mockPlatform.signWechat(timestamp, nonce, body));
        try {
            notifyService.handle(Channel.WECHAT, headers, body, "application/json");
            return "OK";
        } catch (ApiException e) {
            return e.getApiCode().name();
        }
    }

    private NotifyEventRecord awaitNotify(String dedupeKey, String expectedStatus) {
        NotifyEventRecord[] holder = new NotifyEventRecord[1];
        await(() -> notifyRepository.findByDedupeKey(dedupeKey)
                .filter(r -> expectedStatus.equals(r.getProcessStatus()))
                .map(r -> {
                    holder[0] = r;
                    return true;
                }).orElse(false), "回调记录应变为 " + expectedStatus);
        return holder[0];
    }

    private String orderStatus(String no) {
        JsonObject order = api(HttpMethod.GET, "/v1/payments/" + no, null, null);
        if (!order.get("success").getAsBoolean()) {
            return "NOT_FOUND";
        }
        return order.getAsJsonObject("data").getAsJsonObject("payment").get("status").getAsString();
    }

    private long orderRefunded(String no) {
        JsonObject order = api(HttpMethod.GET, "/v1/payments/" + no, null, null);
        return order.getAsJsonObject("data").getAsJsonObject("payment").get("refundedAmount").getAsLong();
    }

    private String refundStatus(String refundNo) {
        JsonObject refund = api(HttpMethod.GET, "/v1/refunds/" + refundNo, null, null);
        if (!refund.get("success").getAsBoolean()) {
            return "NOT_FOUND";
        }
        return refund.getAsJsonObject("data").getAsJsonObject("refund").get("status").getAsString();
    }

    private void await(BooleanSupplier condition, String message) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(150);
        }
        throw new AssertionError("超时未满足条件: " + message);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
