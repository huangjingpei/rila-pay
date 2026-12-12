package com.graddu.rilapay.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 幂等键（Idempotency-Key）落库：同一键 + 同一 body 幂等，同一键 + 不同 body 拒绝。
 * 保留 {@code expiresAt} 时长（02 §1.2 约定 24h），过期由定时任务清理。
 */
@Entity
@Table(name = "api_idempotency")
@Getter
@Setter
public class IdempotencyRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idem_key", nullable = false, unique = true, length = 64)
    private String idemKey;

    @Column(nullable = false, length = 64)
    private String bodyHash;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant expiresAt;
}
