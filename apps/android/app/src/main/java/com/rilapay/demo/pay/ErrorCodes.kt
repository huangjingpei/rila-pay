package com.rilapay.demo.pay

/** 统一错误码（01 §2.5.6）。逻辑判断只允许用 code。 */
object ErrorCodes {

    private data class Meta(val text: String, val retryable: Boolean)

    private val MAP: Map<String, Meta> = mapOf(
        "0" to Meta("成功", false),
        "10001" to Meta("参数缺失或非法", false),
        "10002" to Meta("金额非法", false),
        "10003" to Meta("订单号重复或非法", false),
        "10004" to Meta("场景与端不匹配", false),
        "20001" to Meta("订单不存在", false),
        "20002" to Meta("当前状态不允许该操作", false),
        "20003" to Meta("订单已关闭", false),
        "20004" to Meta("订单已支付", false),
        "20005" to Meta("金额与订单不符", false),
        "20006" to Meta("退款金额超限", false),
        "20007" to Meta("订单已过期", false),
        "30001" to Meta("渠道返回失败", false),
        "30002" to Meta("渠道签名/证书错误", false),
        "30003" to Meta("渠道超时，结果未知", true),
        "30004" to Meta("渠道未开通该产品", false),
        "30005" to Meta("用户标识无效", false),
        "40001" to Meta("无权限", false),
        "40002" to Meta("触发风控/限额", false),
        "40003" to Meta("请求过于频繁", true),
        "50001" to Meta("系统内部错误", true),
        "50002" to Meta("依赖不可用", true),
        "50003" to Meta("请求处理中", true),
        "60001" to Meta("对账文件缺失", true),
        "60002" to Meta("对账任务失败", true)
    )

    fun text(code: String): String = MAP[code]?.text ?: "未知错误（$code）"

    fun isRetryable(code: String): Boolean = MAP[code]?.retryable ?: false
}
