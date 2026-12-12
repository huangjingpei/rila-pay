package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.AlertRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface AlertRecordRepository extends JpaRepository<AlertRecord, Long> {

    List<AlertRecord> findTop200ByOrderByCreatedAtDesc();

    List<AlertRecord> findTop50ByAlertTypeOrderByCreatedAtDesc(String alertType);

    long countByCreatedAtAfter(Instant after);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from AlertRecord a where a.createdAt < :before")
    int deleteByCreatedAtBefore(@Param("before") Instant before);
}
