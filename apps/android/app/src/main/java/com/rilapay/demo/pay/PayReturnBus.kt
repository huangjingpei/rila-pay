package com.rilapay.demo.pay

/**
 * 微信 SDK 回执的总线。
 * 只作为「用户已从微信返回」的信号，不承载支付成功判定 —— 必须再调 P2 查询确认。
 */
object PayReturnBus {

    data class WxResult(val errCode: Int, val receivedAt: Long)

    @Volatile
    private var result: WxResult? = null

    fun publish(errCode: Int) {
        result = WxResult(errCode, System.currentTimeMillis())
    }

    fun consume(): WxResult? {
        val current = result
        result = null
        return current
    }

    fun describe(errCode: Int): String = when (errCode) {
        0 -> "微信 SDK 回执：支付完成（仅提示）"
        -1 -> "微信 SDK 回执：支付失败（常见原因：包名/签名与开放平台不一致、AppID 未绑定商户号）"
        -2 -> "微信 SDK 回执：用户已取消"
        else -> "微信 SDK 回执：errCode=$errCode（仅提示）"
    }
}
