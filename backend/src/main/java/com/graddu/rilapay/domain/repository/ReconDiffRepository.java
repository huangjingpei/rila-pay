package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.ReconDiff;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

public interface ReconDiffRepository extends JpaRepository<ReconDiff, Long> {

    List<ReconDiff> findByBillDateOrderByCreatedAtDesc(LocalDate billDate);

    List<ReconDiff> findByTaskId(String taskId);

    long countByBillDate(LocalDate billDate);
}
