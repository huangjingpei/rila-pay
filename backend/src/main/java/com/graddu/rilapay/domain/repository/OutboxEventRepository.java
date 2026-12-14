package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.OutboxEvent;
import com.graddu.rilapay.domain.enums.OutboxStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    List<OutboxEvent> findTop20ByStatusAndNextRetryAtLessThanEqualOrderByIdAsc(OutboxStatus status, Instant now);

    List<OutboxEvent> findTop50ByOrderByOccurredAtDesc();

    List<OutboxEvent> findByOutTradeNoOrderByOccurredAtDesc(String outTradeNo);

    @Query("select coalesce(max(e.sequence), 0) from OutboxEvent e where e.outTradeNo = :outTradeNo")
    long maxSequence(@Param("outTradeNo") String outTradeNo);
}
