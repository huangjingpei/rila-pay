package com.graddu.rilapay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 全部商户参数集中在此（唯一配置入口），通过环境变量注入。
 * 缺失项不会阻塞启动：由 {@link ChannelRuntimeRegistry} 判定后回落 mock 渠道并告警。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "rilapay")
public class RilapayProperties {

    /** auto | mock | real */
    private String channelMode = "auto";
    /** 真机/扫码设备可访问的地址，如 http://192.168.1.10:8080 */
    private String publicBaseUrl = "";

    private final Event event = new Event();
    private final Security security = new Security();
    private final Wechat wechat = new Wechat();
    private final Alipay alipay = new Alipay();
    private final Mock mock = new Mock();
    private final Compensation compensation = new Compensation();
    private final Limit limit = new Limit();
    private final Circuit circuit = new Circuit();
    private final Console console = new Console();

    @Getter
    @Setter
    public static class Event {
        private String pushUrl = "";
        private boolean enabled = true;
        private int maxAttempts = 8;
        private String retryDelaySeconds = "10,30,60,300,900,3600,10800,21600";
    }

    @Getter
    @Setter
    public static class Security {
        private boolean apiSignatureEnabled = false;
        private String clientPublicKey = "";
        private String clientPublicKeyPath = "";
        private int timestampSkewSeconds = 300;
        private int nonceTtlSeconds = 300;
        /** 幂等键保留时长（02 §1.2「同键 24h」），落库后按该 TTL 清理。 */
        private long idempotencyTtlSeconds = 24 * 3600L;
        /**
         * 平台回调来源 IP 白名单（支持精确 IP 与 CIDR，如 203.0.113.0/24）。
         * 留空不是「静默放行」：启动与首次回调都会写告警（NOTIFY_IP_WHITELIST_MISSING）。
         */
        private java.util.List<String> notifyIpWhitelist = new java.util.ArrayList<>();
        private String eventSecret = "dev-event-secret-change-me";
        private String eventKeyId = "k1";
        /**
         * 生产加固开关（fail-fast）：默认 false，只告警不阻塞启动。
         * 设为 true 且 {@code rilapay.channel-mode=real} 时，若存在危险配置（默认事件密钥 /
         * 回调白名单为空 / 请求验签关闭）或任一渠道未处于 REAL 模式（MOCK/SANDBOX），
         * 启动自检抛异常拒绝启动。
         */
        private boolean productionHardening = false;
    }

    @Getter
    @Setter
    public static class Limit {
        /** 限流总开关：关掉只告警不拦截，用于极端场景救火。 */
        private boolean enabled = true;
        /** 单 IP 每秒请求数（02 §2.0：单 IP 30 QPS）。 */
        private int ipQps = 30;
        /** 单调用方（X-App-Id，缺省回落 clientIp）每秒写请求数（02 §2.0：单用户 5 QPS）。 */
        private int userQps = 5;
        /** 429 时的 Retry-After 秒数。 */
        private int retryAfterSeconds = 1;
        /** 大额告警阈值（分）：单笔 ≥ 该值写告警，不拦截。 */
        private long largeAmountThreshold = 1_000_000L;
        /** 同一 IP 在窗口内下单笔数 ≥ 该值写告警（短时多笔）。 */
        private int burstOrderCount = 10;
        private int burstWindowSeconds = 60;
    }

    @Getter
    @Setter
    public static class Circuit {
        private boolean enabled = true;
        /** 连续失败多少次打开熔断。调高以避免网关抖动误触发；瞬时错误已不计入。 */
        private int failureThreshold = 10;
        /** 熔断打开时长（秒），期间直接返回 50002 不再打渠道。 */
        private int openSeconds = 30;
    }

    @Getter
    @Setter
    public static class Wechat {
        private String mchId = "";
        private String apiV3Key = "";
        private String merchantSerialNumber = "";
        private String merchantPrivateKeyPath = "";
        private String platformCertificatePath = "";
        private String platformPublicKeyPath = "";
        private String platformPublicKeyId = "";
        private String notifyUrl = "";
        private String h5Domain = "";
        private String jsapiAuthDir = "";
        private String jsapiOauthDomain = "";
        private String nativeSiteDomain = "";
        private Map<String, String> appIds = new LinkedHashMap<>();
    }

    @Getter
    @Setter
    public static class Alipay {
        private String appId = "";
        private String appPrivateKey = "";
        private String appPrivateKeyPath = "";
        private String alipayPublicKey = "";
        private String alipayPublicKeyPath = "";
        private String gatewayUrl = "https://openapi.alipay.com/gateway.do";
        private boolean sandbox = false;
        private String notifyUrl = "";
        private String returnUrl = "";
        private String sellerId = "";
        private String wapReturnUrl = "";
    }

    @Getter
    @Setter
    public static class Mock {
        private long notifyDelayMs = 300;
        private long latencyMs = 20;
    }

    @Getter
    @Setter
    public static class Compensation {
        private boolean enabled = true;
        /** 与 application.yml 默认值保持一致：15s（缩短回调丢失时的状态滞后窗口）。 */
        private long scanIntervalMs = 15_000;
        private int payingTimeoutSeconds = 120;
        private int refundTimeoutSeconds = 120;
    }

    @Getter
    @Setter
    public static class Console {
        /** 控制台访问令牌；为空时 /api/console/** 全部拒绝（fail-closed）。 */
        private String adminToken = "";
    }
}
