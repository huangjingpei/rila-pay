package com.graddu.rilapay.domain.entity;

import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.OutboxStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 事件发件箱：保证「状态迁移成功」与「事件产生」同库同事务，异步投递（02 §3.5）。
 */
@Entity
@Table(name = "outbox_event")
@Getter
@Setter
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 40)
    private String eventId;

    @Column(nullable = false, length = 64)
    private String eventType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Channel channel;

    @Column(nullable = false, length = 32)
    private String outTradeNo;

    @Column(length = 32)
    private String outRefundNo;

    @Column(nullable = false)
    private long sequence;

    @Lob
    @Column(nullable = false)
    private String payload;

    @Column(nullable = false)
    private Instant occurredAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private OutboxStatus status;

    @Column(nullable = false)
    private int attempts;

    private Instant nextRetryAt;

    @Column(length = 512)
    private String lastError;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant pushedAt;
}
