package com.graddu.rilapay.domain.entity;

import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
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

/**
 * 账单文件元信息（02 §2.13）：原始文件落本地/对象存储，记录校验和。
 */
@Entity
@Table(name = "statement_file")
@Getter
@Setter
public class StatementFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private LocalDate billDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Channel channel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private BillType billType;

    @Column(nullable = false, length = 512)
    private String filePath;

    @Column(length = 1024)
    private String fileUrl;

    @Column(nullable = false, length = 64)
    private String checksum;

    @Column(nullable = false)
    private int recordCount;

    @Column(nullable = false)
    private long totalAmount;

    @Column(nullable = false)
    private long refundAmount;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant urlExpireAt;
}
