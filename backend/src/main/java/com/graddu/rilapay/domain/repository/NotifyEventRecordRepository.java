package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.NotifyEventRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface NotifyEventRecordRepository extends JpaRepository<NotifyEventRecord, Long> {

    /** 按幂等键取记录：去重必须看「处理状态」，不能只看「见过」。 */
    Optional<NotifyEventRecord> findByDedupeKey(String dedupeKey);

    List<NotifyEventRecord> findTop100ByOrderByReceivedAtDesc();

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update NotifyEventRecord n set n.attempts = n.attempts + 1 where n.dedupeKey = :dedupeKey")
    int incrementAttempts(@Param("dedupeKey") String dedupeKey);
}
