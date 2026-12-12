package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.ApiNonceRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface ApiNonceRecordRepository extends JpaRepository<ApiNonceRecord, Long> {

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from ApiNonceRecord n where n.expiresAt < :before")
    int deleteByExpiresAtBefore(@Param("before") Instant before);
}
