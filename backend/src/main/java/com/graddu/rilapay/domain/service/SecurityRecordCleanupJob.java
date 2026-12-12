package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.domain.repository.AlertRecordRepository;
import com.graddu.rilapay.domain.repository.ApiNonceRecordRepository;
import com.graddu.rilapay.domain.repository.IdempotencyRecordRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * 落库的防重放/幂等/告警记录按 TTL 清理，避免表无限增长。
 * 用 @Scheduled 而不是「超过 N 条整体清空」：后者会让已用过的 nonce/幂等键「复活」（03 §4.2 P1-7）。
 */
@Slf4j
@Component
public class SecurityRecordCleanupJob {

    /** 告警保留 30 天，足够财务与运维复盘一个对账周期。 */
    private static final Duration ALERT_RETENTION = Duration.ofDays(30);

    private final ApiNonceRecordRepository nonceRepository;
    private final IdempotencyRecordRepository idempotencyRepository;
    private final AlertRecordRepository alertRecordRepository;

    public SecurityRecordCleanupJob(ApiNonceRecordRepository nonceRepository,
                                    IdempotencyRecordRepository idempotencyRepository,
                                    AlertRecordRepository alertRecordRepository) {
        this.nonceRepository = nonceRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.alertRecordRepository = alertRecordRepository;
    }

    @Scheduled(initialDelayString = "60000", fixedDelayString = "${rilapay.security.cleanup-interval-ms:600000}")
    public void cleanup() {
        Instant now = Instant.now();
        try {
            int nonces = nonceRepository.deleteByExpiresAtBefore(now);
            int keys = idempotencyRepository.deleteByExpiresAtBefore(now);
            int alerts = alertRecordRepository.deleteByCreatedAtBefore(now.minus(ALERT_RETENTION));
            if (nonces + keys + alerts > 0) {
                log.info("清理过期安全记录 nonce={} idempotency={} alert={}", nonces, keys, alerts);
            }
        } catch (Exception e) {
            log.warn("清理过期安全记录失败: {}", e.getMessage());
        }
    }
}
