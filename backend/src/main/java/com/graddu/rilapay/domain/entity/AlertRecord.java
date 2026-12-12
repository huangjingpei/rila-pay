package com.graddu.rilapay.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 告警落库（不是「只打日志」）：资金不一致、差异、限流、安全事件都必须留下可查询的痕迹。
 *
 * @see com.graddu.rilapay.domain.service.AlertService
 */
@Entity
@Table(name = "alert_record")
@Getter
@Setter
public class AlertRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String alertId;

    /** 告警类型，全大写下划线，如 AMOUNT_MISMATCH / RECON_DIFF / NOTIFY_IP_REJECTED。 */
    @Column(nullable = false, length = 64)
    private String alertType;

    /** WARN / ERROR / CRITICAL。 */
    @Column(nullable = false, length = 16)
    private String severity;

    @Column(length = 32)
    private String outTradeNo;

    @Column(length = 255)
    private String summary;

    @Lob
    private String detailJson;

    @Column(nullable = false)
    private Instant createdAt;
}
