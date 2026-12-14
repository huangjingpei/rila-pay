package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.ReconTask;
import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ReconTaskRepository extends JpaRepository<ReconTask, Long> {

    Optional<ReconTask> findByTaskId(String taskId);

    Optional<ReconTask> findByBillDateAndChannelAndBillType(LocalDate billDate, Channel channel, BillType billType);

    List<ReconTask> findByBillDateOrderByCreatedAtDesc(LocalDate billDate);

    List<ReconTask> findTop100ByOrderByCreatedAtDesc();
}
