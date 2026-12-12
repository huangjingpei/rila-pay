package com.graddu.rilapay.api.dto;

import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.DiffType;
import com.graddu.rilapay.domain.enums.HandleStatus;
import com.graddu.rilapay.domain.enums.Scene;
import com.graddu.rilapay.domain.enums.TaskStatus;
import com.graddu.rilapay.domain.view.Views;

import java.util.List;
import java.util.Map;

/**
 * 对外 API 的请求/响应 DTO（字段口径见 02 文档第 2 章）。
 */
public final class Dtos {

    private Dtos() {
    }

    // ---------------------------------------------------------------- 支付
    public record CreatePaymentRequest(
            String outTradeNo,
            Channel channel,
            Scene scene,
            Long amount,
            String currency,
            String subject,
            String description,
            String expireAt,
            String clientIp,
            String openId,
            String appId,
            String returnUrl,
            String attach
    ) {
    }

    public record PaymentData(Views.PaymentView payment) {
    }

    public record QueryPaymentData(boolean stale, String queriedAt, Views.PaymentView payment) {
    }

    public record ClosePaymentData(boolean closed, Views.PaymentView payment) {
    }

    public record SyncPaymentData(Views.PaymentView payment, boolean changed, String previousStatus,
                                  String syncSource) {
    }

    // ---------------------------------------------------------------- 退款
    public record CreateRefundRequest(
            String outRefundNo,
            String outTradeNo,
            Long refundAmount,
            Long totalAmount,
            String reason,
            String attach
    ) {
    }

    public record RefundData(Views.RefundView refund) {
    }

    public record RefundQueryData(Views.RefundView refund, boolean stale) {
    }

    public record RetryRefundData(Views.RefundView refund, int attemptCount) {
    }

    // ---------------------------------------------------------------- 对账
    public record ReconCreateRequest(String billDate, Channel channel, BillType billType, Boolean force) {
    }

    public record ReconTaskData(
            String taskId,
            String billDate,
            Channel channel,
            BillType billType,
            TaskStatus status,
            boolean reused,
            String createdAt,
            Integer channelCount,
            Integer localCount,
            Integer matchedCount,
            Integer diffCount,
            Long channelAmount,
            Long localAmount,
            String startedAt,
            String finishedAt,
            String errorCode
    ) {
    }

    public record DiffData(
            String diffId,
            String billDate,
            Channel channel,
            DiffType diffType,
            String outTradeNo,
            String channelTradeNo,
            long localAmount,
            long channelAmount,
            String localStatus,
            String channelStatus,
            HandleStatus handleStatus,
            String handleRemark,
            String createdAt,
            String handledAt
    ) {
    }

    public record PageData<T>(List<T> list, int pageNo, int pageSize, long total, boolean hasNext) {
    }

    public record StatementData(
            String billDate,
            Channel channel,
            BillType billType,
            String fileUrl,
            String urlExpireAt,
            String checksum,
            int recordCount,
            long totalAmount,
            long refundAmount
    ) {
    }

    // ------------------------------------------------------------ 能力查询
    public record SceneCapData(
            Scene scene,
            boolean available,
            String productName,
            Map<String, Object> limits,
            List<String> requiredFields,
            boolean supportsPartialRefund,
            String reasonCode,
            String reasonMessage
    ) {
    }

    public record ChannelCapData(
            Channel channel,
            boolean available,
            String mode,
            String reasonCode,
            String reasonMessage,
            List<SceneCapData> scenes
    ) {
    }

    public record CapabilityData(List<ChannelCapData> channels, String updatedAt) {
    }

    // ------------------------------------------------------------ 运维/演示
    public record ChannelStatusData(
            String channel,
            String mode,
            boolean available,
            List<String> missingConfig,
            String message
    ) {
    }

    /** 告警条目（不含内部主键，02 §1.3「data 中不返回内部 ID」）。 */
    public record AlertData(
            String alertId,
            String alertType,
            String severity,
            String outTradeNo,
            String summary,
            String createdAt
    ) {
    }

    /** 进程内指标快照（一期不引 actuator，见 03 §4.2 P1-11 取舍）。 */
    public record MetricsData(Map<String, Long> counters, String collectedAt) {
    }
}
