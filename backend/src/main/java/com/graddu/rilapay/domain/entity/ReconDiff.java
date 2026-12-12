package com.graddu.rilapay.domain.entity;

import com.graddu.rilapay.domain.enums.Channel;
import com.graddu.rilapay.domain.enums.DiffType;
import com.graddu.rilapay.domain.enums.HandleStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "recon_diff")
@Getter
@Setter
public class ReconDiff {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 40)
    private String diffId;

    @Column(nullable = false, length = 32)
    private String taskId;

    @Column(nullable = false)
    private LocalDate billDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Channel channel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private DiffType diffType;

    @Column(length = 32)
    private String outTradeNo;

    @Column(length = 64)
    private String channelTradeNo;

    @Column(nullable = false)
    private long localAmount;

    @Column(nullable = false)
    private long channelAmount;

    @Column(length = 16)
    private String localStatus;

    @Column(length = 32)
    private String channelStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private HandleStatus handleStatus;

    @Column(length = 255)
    private String handleRemark;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant handledAt;
}
