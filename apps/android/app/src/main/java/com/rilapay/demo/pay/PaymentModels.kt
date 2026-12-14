package com.rilapay.demo.pay

import org.json.JSONObject

/** 统一错误码异常；渠道原始码保留在 channelCode 供排查（01 §2.5.6）。 */
class ApiException(
    val code: String,
    message: String,
    val channelCode: String? = null,
    val channelMessage: String? = null,
    val httpStatus: Int = 200,
    val requestId: String? = null
) : Exception(message) {

    val retryable: Boolean get() = ErrorCodes.isRetryable(code)

    fun display(): String {
        val base = "${ErrorCodes.text(code)}（$code）"
        return if (channelCode.isNullOrBlank()) base else "$base · channelCode=$channelCode"
    }
}

data class Payment(
    val outTradeNo: String,
    val channel: String,
    val scene: String,
    val status: String,
    val amount: Long,
    val paidAmount: Long,
    val refundedAmount: Long,
    val channelTradeNo: String?,
    val expireAt: String?,
    val createdAt: String?,
    val paidAt: String?,
    val nextAction: String,
    val channelParams: JSONObject
) {
    val isFinal: Boolean get() = status == "PAID" || status == "CLOSED" || status == "REFUNDED"

    companion object {
        fun from(json: JSONObject): Payment = Payment(
            outTradeNo = json.optString("outTradeNo"),
            channel = json.optString("channel"),
            scene = json.optString("scene"),
            status = json.optString("status"),
            amount = json.optLong("amount"),
            paidAmount = json.optLong("paidAmount"),
            refundedAmount = json.optLong("refundedAmount"),
            channelTradeNo = json.optString("channelTradeNo").ifBlank { null },
            expireAt = json.optString("expireAt").ifBlank { null },
            createdAt = json.optString("createdAt").ifBlank { null },
            paidAt = json.optString("paidAt").ifBlank { null },
            nextAction = json.optString("nextAction", "NONE"),
            channelParams = json.optJSONObject("channelParams") ?: JSONObject()
        )
    }
}

data class QueryResult(
    val payment: Payment,
    val stale: Boolean,
    val queriedAt: String?
)

data class SceneCapability(
    val scene: String,
    val available: Boolean,
    val productName: String,
    val reasonCode: String?,
    val reasonMessage: String?
)

data class ChannelCapability(
    val channel: String,
    val mode: String,
    val available: Boolean,
    val scenes: List<SceneCapability>
) {
    fun scene(scene: String): SceneCapability? = scenes.firstOrNull { it.scene == scene }
    /** 服务端渠道模式：SANDBOX / REAL / MOCK，客户端据此切换支付 SDK 环境。 */
    fun isSandbox(): Boolean = mode.equals("SANDBOX", ignoreCase = true)
}

/** 金额换算：分 ↔ 元，全部走整数/定点，禁止浮点（契约 1.5）。 */
object Money {
    fun fenToYuan(fen: Long): String {
        val sign = if (fen < 0) "-" else ""
        val abs = kotlin.math.abs(fen)
        return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
    }
}
