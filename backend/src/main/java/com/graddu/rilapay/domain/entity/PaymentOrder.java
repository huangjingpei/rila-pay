package com.graddu.rilapay.domain.entity;

import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.ChannelMode;
import com.graddu.rilapay.domain.enums.NextAction;
import com.graddu.rilapay.domain.enums.PaymentStatus;
import com.graddu.rilapay.domain.enums.Scene;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "pay_order")
@Getter
@Setter
public class PaymentOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 32)
    private String outTradeNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Channel channel;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private ChannelMode channelMode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Scene scene;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PaymentStatus status;

    @Column(nullable = false)
    private long amount;

    @Column(nullable = false)
    private long paidAmount;

    @Column(nullable = false)
    private long refundedAmount;

    @Column(nullable = false, length = 3)
    private String currency = "CNY";

    @Column(nullable = false, length = 127)
    private String subject;

    @Column(length = 255)
    private String description;

    @Column(length = 127)
    private String attach;

    @Column(length = 32)
    private String appId;

    @Column(length = 64)
    private String openId;

    @Column(length = 64)
    private String clientIp;

    @Column(length = 512)
    private String returnUrl;

    @Column(length = 64)
    private String channelTradeNo;

    private Instant expireAt;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant paidAt;

    private Instant closedAt;

    @Column(length = 64)
    private String closeReason;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private NextAction nextAction;

    @Lob
    private String channelParamsJson;

    private Instant prepayCreatedAt;

    @Column(nullable = false)
    private int eventSequence;

    @Version
    private Long version;
}
