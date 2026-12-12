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
 * 请求 nonce（防重放）。落库而不是放进程内存：多实例部署时内存 Map 各自独立，
 * 重放请求打到另一个实例即可绕过（03 §4.2 P1-7）。
 */
@Entity
@Table(name = "api_nonce")
@Getter
@Setter
public class ApiNonceRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 唯一索引即去重依据：并发插入只有一条能成功。 */
    @Column(nullable = false, unique = true, length = 64)
    private String nonce;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant expiresAt;

    public static ApiNonceRecord of(String nonce, Instant now, Instant expiresAt) {
        ApiNonceRecord record = new ApiNonceRecord();
        record.setNonce(nonce);
        record.setCreatedAt(now);
        record.setExpiresAt(expiresAt);
        return record;
    }
}
