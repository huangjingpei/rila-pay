package com.graddu.rilapay.domain.entity;

import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.RefundStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "refund_order")
@Getter
@Setter
public class RefundOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 32)
    private String outRefundNo;

    @Column(nullable = false, length = 32)
    private String outTradeNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Channel channel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RefundStatus status;

    @Column(nullable = false)
    private long refundAmount;

    @Column(nullable = false)
    private long totalAmount;

    @Column(length = 64)
    private String channelRefundNo;

    @Column(length = 80)
    private String reason;

    @Column(length = 127)
    private String attach;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant refundedAt;

    @Column(length = 8)
    private String failCode;

    @Column(nullable = false)
    private int attemptCount;

    private Instant lastAttemptAt;

    @Version
    private Long version;
}
