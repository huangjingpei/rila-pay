package com.graddu.rilapay.channel.mock;

import com.graddu.rilapay.channel.ChannelError;
import com.graddu.rilapay.channel.ChannelException;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.Crypto;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Times;
import com.graddu.rilapay.config.LocalServerAddress;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.enums.Channel;
import com.google.gson.JsonObject;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 模拟平台：自建 RSA 密钥对 + AES-256-GCM 加密 + 真实 HTTP 自回调，
 * 让「验签 → 解密 → 幂等 → 状态机 → 应答 → 事件」这条真实链路在无商户密钥时也能跑通。
 */
@Slf4j
@Component
public class MockPlatform {

    public static final String WECHAT_MCH_ID = "1900000001";
    public static final String WECHAT_APP_ID = "wxMOCKAPPID0000001";
    public static final String ALIPAY_APP_ID = "202100MOCK0000001";
    public static final String ALIPAY_SELLER_ID = "2088000000000001";
    public static final String PLATFORM_SERIAL = "MOCK_PLATFORM_SERIAL_01";
    public static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";

    private static final DateTimeFormatter ALIPAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));

    private final RilapayProperties properties;
    private final LocalServerAddress address;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(2);
    private final KeyPair wechatPlatformKey = Crypto.generateRsaKeyPair();
    private final KeyPair alipayPlatformKey = Crypto.generateRsaKeyPair();

    public MockPlatform(RilapayProperties properties, LocalServerAddress address) {
        this.properties = properties;
        this.address = address;
    }

    public PublicKey wechatPlatformPublicKey() {
        return wechatPlatformKey.getPublic();
    }

    public PublicKey alipayPlatformPublicKey() {
        return alipayPlatformKey.getPublic();
    }

    private PrivateKey wechatPlatformPrivateKey() {
        return wechatPlatformKey.getPrivate();
    }

    private PrivateKey alipayPlatformPrivateKey() {
        return alipayPlatformKey.getPrivate();
    }

    // ------------------------------------------------------------------ 支付宝
    public String signAlipay(Map<String, String> params) {
        return Crypto.signSha256Rsa(alipayPlatformPrivateKey(), alipaySignContent(params));
    }

    public boolean verifyAlipay(Map<String, String> params) {
        String sign = params.get("sign");
        if (sign == null) {
            return false;
        }
        return Crypto.verifySha256Rsa(alipayPlatformPublicKey(), alipaySignContent(params), sign);
    }

    private String alipaySignContent(Map<String, String> params) {
        Map<String, String> sorted = new TreeMap<>(params);
        sorted.remove("sign");
        sorted.remove("sign_type");
        StringBuilder sb = new StringBuilder();
        sorted.forEach((k, v) -> {
            if (v != null && !v.isBlank()) {
                sb.append(sb.length() == 0 ? "" : "&").append(k).append('=').append(v);
            }
        });
        return sb.toString();
    }

    // ------------------------------------------------------------------ 微信
    public String signWechat(String timestamp, String nonce, String body) {
        return Crypto.signSha256Rsa(wechatPlatformPrivateKey(), timestamp + "\n" + nonce + "\n" + body + "\n");
    }

    public boolean verifyWechat(String timestamp, String nonce, String body, String signature) {
        return Crypto.verifySha256Rsa(wechatPlatformPublicKey(),
                timestamp + "\n" + nonce + "\n" + body + "\n", signature);
    }

    public JsonObject decryptWechatResource(JsonObject resource) {
        try {
            String ciphertext = resource.get("ciphertext").getAsString();
            String nonce = resource.get("nonce").getAsString();
            String associatedData = resource.has("associated_data") ? resource.get("associated_data").getAsString() : "";
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(API_V3_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                    new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
            if (!associatedData.isEmpty()) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(ciphertext));
            return Json.parseObject(new String(plain, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new ChannelException(ChannelError.of(ApiCode.CHANNEL_SIGN_ERROR, "DECRYPT_FAIL", e.getMessage()));
        }
    }

    private String encryptWechatResource(String plainJson, String associatedData, String nonce) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(API_V3_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                    new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(cipher.doFinal(plainJson.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("mock 加密失败", e);
        }
    }

    // -------------------------------------------------------------- 回调投递
    public void deliverWechatNotify(JsonObject transactionOrRefund, String eventType, String eventId) {
        JsonObject resource = new JsonObject();
        String nonce = com.graddu.rilapay.common.Ids.hex(12);
        String originalType = eventType.startsWith("REFUND") ? "refund" : "transaction";
        resource.addProperty("algorithm", "AEAD_AES_256_GCM");
        resource.addProperty("ciphertext", encryptWechatResource(Json.toJson(transactionOrRefund), originalType, nonce));
        resource.addProperty("original_type", originalType);
        resource.addProperty("associated_data", originalType);
        resource.addProperty("nonce", nonce);

        JsonObject payload = new JsonObject();
        payload.addProperty("id", eventId);
        payload.addProperty("create_time", Times.iso(Instant.now()));
        payload.addProperty("event_type", eventType);
        payload.addProperty("resource_type", "encrypt-resource");
        payload.add("resource", resource);
        payload.addProperty("summary", "mock " + eventType);

        String body = Json.toJson(payload);
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String headerNonce = com.graddu.rilapay.common.Ids.hex(16);
        String signature = signWechat(timestamp, headerNonce, body);

        HttpRequest request = HttpRequest.newBuilder(URI.create(address.localBase() + "/v1/notify/wechat"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("Wechatpay-Signature", signature)
                .header("Wechatpay-Timestamp", timestamp)
                .header("Wechatpay-Nonce", headerNonce)
                .header("Wechatpay-Serial", PLATFORM_SERIAL)
                .header("Wechatpay-Signature-Type", "WECHATPAY2-SHA256-RSA2048")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        submit(request, "WECHAT");
    }

    public void deliverAlipayNotify(Map<String, String> params) {
        Map<String, String> signed = new LinkedHashMap<>(params);
        signed.put("sign_type", "RSA2");
        signed.put("sign", signAlipay(signed));
        StringBuilder form = new StringBuilder();
        signed.forEach((k, v) -> {
            if (form.length() > 0) {
                form.append('&');
            }
            form.append(URLEncoder.encode(k, StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8));
        });
        HttpRequest request = HttpRequest.newBuilder(URI.create(address.localBase() + "/v1/notify/alipay"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString(), StandardCharsets.UTF_8))
                .build();
        submit(request, "ALIPAY");
    }

    private void submit(HttpRequest request, String channel) {
        long delay = Math.max(0, properties.getMock().getNotifyDelayMs());
        executor.schedule(() -> {
            try {
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                log.info("[MOCK-{}] 回调投递完成 status={} body={}", channel, response.statusCode(), response.body());
            } catch (Exception e) {
                log.error("[MOCK-{}] 回调投递失败: {}", channel, e.getMessage());
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    /** 直接投递一个事件（用于演示重复投递/关单后补发成功）。 */
    public void deliverWechatEvent(JsonObject payload) {
        String body = Json.toJson(payload);
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = com.graddu.rilapay.common.Ids.hex(16);
        HttpRequest request = HttpRequest.newBuilder(URI.create(address.localBase() + "/v1/notify/wechat"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("Wechatpay-Signature", signWechat(timestamp, nonce, body))
                .header("Wechatpay-Timestamp", timestamp)
                .header("Wechatpay-Nonce", nonce)
                .header("Wechatpay-Serial", PLATFORM_SERIAL)
                .header("Wechatpay-Signature-Type", "WECHATPAY2-SHA256-RSA2048")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        submit(request, "WECHAT");
    }

    public JsonObject buildWechatEvent(JsonObject plain, String eventType, String eventId) {
        JsonObject resource = new JsonObject();
        String nonce = com.graddu.rilapay.common.Ids.hex(12);
        String originalType = eventType.startsWith("REFUND") ? "refund" : "transaction";
        resource.addProperty("algorithm", "AEAD_AES_256_GCM");
        resource.addProperty("ciphertext", encryptWechatResource(Json.toJson(plain), originalType, nonce));
        resource.addProperty("original_type", originalType);
        resource.addProperty("associated_data", originalType);
        resource.addProperty("nonce", nonce);

        JsonObject payload = new JsonObject();
        payload.addProperty("id", eventId);
        payload.addProperty("create_time", Times.iso(Instant.now()));
        payload.addProperty("event_type", eventType);
        payload.addProperty("resource_type", "encrypt-resource");
        payload.add("resource", resource);
        payload.addProperty("summary", "mock " + eventType);
        return payload;
    }

    public String alipayTime(Instant instant) {
        return ALIPAY_TIME.format(instant);
    }

    public String yuan(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
