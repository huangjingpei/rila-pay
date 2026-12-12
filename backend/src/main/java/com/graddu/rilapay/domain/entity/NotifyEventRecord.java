package com.graddu.rilapay.domain.entity;

import com.graddu.rilapay.domain.enums.Channel;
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
 * 平台回调原始报文与幂等记录（01 §2.3 pay_notify_event / 02 §2.8）。
 */
@Entity
@Table(name = "notify_event")
@Getter
@Setter
public class NotifyEventRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** channel + ":" + 平台事件 ID（支付宝无事件 ID，用订单号+状态+时间哈希） */
    @Column(nullable = false, unique = true, length = 160)
    private String dedupeKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Channel channel;

    @Column(nullable = false, length = 128)
    private String eventId;

    @Column(length = 64)
    private String eventType;

    @Column(length = 64)
    private String bodyHash;

    @Lob
    private String rawBody;

    @Lob
    private String headersJson;

    @Column(nullable = false, length = 16)
    private String verifyResult;

    @Column(nullable = false, length = 16)
    private String processStatus;

    /** 处理尝试次数：失败后平台重投会累加，超过阈值置 DEAD（不再重试）。 */
    @Column(nullable = false)
    private int attempts;

    @Column(length = 255)
    private String note;

    @Column(nullable = false)
    private Instant receivedAt;

    private Instant processedAt;
}
