package com.graddu.rilapay.api;

import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Crypto;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.config.RilapayProperties;
import com.graddu.rilapay.domain.entity.ApiNonceRecord;
import com.graddu.rilapay.domain.entity.IdempotencyRecord;
import com.graddu.rilapay.domain.repository.ApiNonceRecordRepository;
import com.graddu.rilapay.domain.repository.IdempotencyRecordRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;

/**
 * 验签 / 防重放 / 幂等键校验（02 §1.6）。
 * 关闭签名校验时仍然校验时间戳与 nonce，避免「重放」这一低成本攻击面。
 * nonce 与幂等键**落库**（唯一索引去重），不再是进程内 Map：多实例部署下依然有效（03 §4.2 P1-7）。
 */
@Slf4j
@Component
@Order(1)
public class ApiSecurityFilter extends OncePerRequestFilter {

    private final RilapayProperties properties;
    private final ApiNonceRecordRepository nonceRepository;
    private final IdempotencyRecordRepository idempotencyRepository;

    public ApiSecurityFilter(RilapayProperties properties, ApiNonceRecordRepository nonceRepository,
                             IdempotencyRecordRepository idempotencyRepository) {
        this.properties = properties;
        this.nonceRepository = nonceRepository;
        this.idempotencyRepository = idempotencyRepository;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith("/v1/") || path.startsWith("/v1/notify/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpServletRequest effective = request;
        try {
            if (request.getContentLengthLong() > 0 || "POST".equalsIgnoreCase(request.getMethod())) {
                effective = new CachedBodyRequestWrapper(request);
            }
            String timestamp = request.getHeader("X-Timestamp");
            String nonce = request.getHeader("X-Nonce");
            if (timestamp == null || nonce == null) {
                throw new ApiException(ApiCode.UNAUTHORIZED, "缺少 X-Timestamp / X-Nonce 请求头");
            }
            long ts;
            try {
                ts = Long.parseLong(timestamp);
            } catch (NumberFormatException e) {
                throw new ApiException(ApiCode.UNAUTHORIZED, "X-Timestamp 必须为秒级时间戳");
            }
            long skew = Math.abs(System.currentTimeMillis() / 1000 - ts);
            if (skew > properties.getSecurity().getTimestampSkewSeconds()) {
                Metrics.inc(Metrics.SECURITY_REPLAY);
                throw new ApiException(ApiCode.UNAUTHORIZED, "请求时间戳超出允许窗口 ±"
                        + properties.getSecurity().getTimestampSkewSeconds() + " 秒");
            }
            claimNonce(nonce);

            String idempotencyKey = request.getHeader("Idempotency-Key");
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                checkIdempotency(idempotencyKey, Crypto.sha256Hex(readBody(effective)));
            }

            if (properties.getSecurity().isApiSignatureEnabled()) {
                String signature = request.getHeader("X-Signature");
                if (signature == null) {
                    throw new ApiException(ApiCode.UNAUTHORIZED, "缺少 X-Signature");
                }
                String publicKey = resolveClientPublicKey();
                String content = request.getMethod() + "\n" + request.getRequestURI()
                        + (request.getQueryString() == null ? "" : "?" + request.getQueryString())
                        + "\n" + timestamp + "\n" + nonce + "\n" + Crypto.sha256Hex(readBody(effective));
                if (!Crypto.verifySha256Rsa(Crypto.readPublicKey(publicKey), content, signature)) {
                    throw new ApiException(ApiCode.UNAUTHORIZED, "请求验签失败");
                }
            }
            chain.doFilter(effective, response);
        } catch (ApiException e) {
            response.setStatus(e.getApiCode().httpStatus());
            response.setContentType("application/json;charset=UTF-8");
            if (e.getApiCode() == ApiCode.RATE_LIMITED) {
                response.setHeader("Retry-After", String.valueOf(
                        Math.max(1, properties.getLimit().getRetryAfterSeconds())));
            }
            response.getWriter().write(Json.toJson(new com.graddu.rilapay.common.ApiResponse<>(false,
                    e.getApiCode().code(), e.getMessage(),
                    com.graddu.rilapay.common.RequestContext.requestId(),
                    com.graddu.rilapay.common.RequestContext.traceId(), null, null)));
        }
    }

    /** nonce 落库去重：唯一索引冲突即「重放」，与时间戳窗口共同构成防重放。 */
    private void claimNonce(String nonce) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(Math.max(1, properties.getSecurity().getNonceTtlSeconds()));
        try {
            nonceRepository.saveAndFlush(ApiNonceRecord.of(nonce, now, expiresAt));
        } catch (DataIntegrityViolationException e) {
            Metrics.inc(Metrics.SECURITY_REPLAY);
            log.warn("拒绝重放请求：nonce 已使用 nonce={}", nonce);
            throw new ApiException(ApiCode.UNAUTHORIZED, "X-Nonce 重复（疑似重放）");
        }
    }

    /** 幂等键：同键同 body 放行（幂等），同键不同 body 拒绝。 */
    private void checkIdempotency(String key, String bodyHash) {
        IdempotencyRecord existing = idempotencyRepository.findByIdemKey(key).orElse(null);
        if (existing != null) {
            if (!existing.getBodyHash().equals(bodyHash)) {
                throw new ApiException(ApiCode.PARAM_INVALID, "Idempotency-Key 已用于不同请求体");
            }
            return;
        }
        Instant now = Instant.now();
        IdempotencyRecord record = new IdempotencyRecord();
        record.setIdemKey(key);
        record.setBodyHash(bodyHash);
        record.setCreatedAt(now);
        record.setExpiresAt(now.plusSeconds(Math.max(60, properties.getSecurity().getIdempotencyTtlSeconds())));
        try {
            idempotencyRepository.saveAndFlush(record);
        } catch (DataIntegrityViolationException e) {
            // 并发同键：回读后再比对 body
            IdempotencyRecord concurrent = idempotencyRepository.findByIdemKey(key).orElse(null);
            if (concurrent != null && !concurrent.getBodyHash().equals(bodyHash)) {
                throw new ApiException(ApiCode.PARAM_INVALID, "Idempotency-Key 已用于不同请求体");
            }
        }
    }

    private String resolveClientPublicKey() {
        RilapayProperties.Security security = properties.getSecurity();
        if (security.getClientPublicKey() != null && !security.getClientPublicKey().isBlank()) {
            return security.getClientPublicKey();
        }
        if (security.getClientPublicKeyPath() != null && !security.getClientPublicKeyPath().isBlank()) {
            return security.getClientPublicKeyPath();
        }
        throw new ApiException(ApiCode.DEPENDENCY_UNAVAILABLE, "已开启请求验签，但未配置 RILAPAY_CLIENT_PUBLIC_KEY");
    }

    private String readBody(HttpServletRequest request) {
        if (request instanceof CachedBodyRequestWrapper wrapper) {
            return wrapper.body();
        }
        return "";
    }
}
