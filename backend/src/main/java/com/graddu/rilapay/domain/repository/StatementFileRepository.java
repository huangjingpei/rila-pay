package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.StatementFile;
import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

public interface StatementFileRepository extends JpaRepository<StatementFile, Long> {

    Optional<StatementFile> findTopByBillDateAndChannelAndBillTypeOrderByCreatedAtDesc(
            LocalDate billDate, Channel channel, BillType billType);
}
