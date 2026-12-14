package com.rilapay.demo

/**
 * 端侧配置集中点。切换 stub / 生产只改这里与 app/build.gradle 的 buildConfigField。
 *
 * 契约约束：
 * - 客户端只允许出现统一接口路径（/v1/payments、/v1/capabilities），不得出现
 *   /wechat/...、/alipay/... 或微信/支付宝的渠道接口名（01 §2.5.1 单一入口）。
 * - 渠道差异唯一入口是 channel 枚举与响应里的 channelParams。
 */
object AppConfig {

    /** 'stub' | 'prod'，仅用于日志与提示文案 */
    const val ENV = "prod"

    /** 统一支付服务基地址（含 /v1）。stub 默认指向宿主机，由 BuildConfig 提供 */
    val BASE_URL: String = BuildConfig.PAY_BASE_URL

    /**
     * 签名模式：
     * - "stub"       固定占位签名，仅本地 Stub 网关放行
     * - "signService" 由商户侧签名服务代签（私钥不入 APK，01 §2.10）
     * 生产必须使用 signService 或后端直连网关，见 docs/06 阻塞点 B3。
     */
    const val SIGN_MODE = "stub"
    const val SIGN_SERVICE_URL = "" // 例：https://pay.example.com/v1/auth/sign

    /** 微信开放平台移动应用 AppID（占位；必须与包名 + 应用签名一并登记后才可拉起） */
    val WECHAT_APP_ID: String = BuildConfig.WECHAT_APP_ID

    /**
     * 支付宝 SDK 环境的「兜底」开关，仅在 /v1/capabilities 尚未返回时使用。
     *
     * 真正的环境以服务端返回为准：MainActivity 在能力查询后读取支付宝渠道的 mode
     * （SANDBOX / REAL / MOCK）动态调用 EnvUtils.setEnv，因此切生产只需改服务端
     * ALIPAY_SANDBOX=false，无需改客户端、重新发版。官方要求沙箱联调必须在客户端切环境，
     * 否则 SDK 会按生产环境校验沙箱数据而失败。
     *
     * 当前兜底为 true，因为本 APK 用于沙箱联调；若 capabilities 查询失败且用户直接点支付，
     * 会以沙箱环境拉起（与服务端沙箱单一致）。生产发布时把此值改为 false 即可。
     */
    const val ALIPAY_SANDBOX_FALLBACK = true

    const val CHANNEL_WECHAT = "WECHAT"
    const val CHANNEL_ALIPAY = "ALIPAY"

    /** App 内支付固定 APP 场景 */
    const val SCENE = "APP"

    /** 契约 2.0 客户端超时（毫秒） */
    const val TIMEOUT_CREATE_MS = 3000
    const val TIMEOUT_QUERY_MS = 2000
    const val TIMEOUT_CLOSE_MS = 3000
    const val TIMEOUT_CAPABILITY_MS = 1000

    /** 结果确认轮询：契约要求单订单 2 QPS，这里 2s 一次，最多 45 次（90s） */
    const val POLL_INTERVAL_MS = 2000L
    const val POLL_MAX_TIMES = 45
}
