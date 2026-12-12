package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.api.dto.Dtos;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 每日账务平衡校验（01 §2.9）：每天固定时间为每个渠道发起 T-1 交易账单对账。
 * 差异会落 `recon_diff` 并写 `RECON_DIFF` 告警，形成「不平账清单」；人工/自动修复入口仍未实现（见 03 §6.2.2）。
 */
@Slf4j
@Component
public class ReconDailyJob {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ReconService reconService;

    public ReconDailyJob(ReconService reconService) {
        this.reconService = reconService;
    }

    @Scheduled(cron = "${rilapay.recon.daily-cron:0 30 2 * * *}")
    public void runDaily() {
        LocalDate target = LocalDate.now(ZONE).minusDays(1);
        for (Channel channel : Channel.values()) {
            try {
                Dtos.ReconTaskData task = reconService.create(
                        new Dtos.ReconCreateRequest(target.toString(), channel, BillType.TRADE, false));
                log.info("每日对账已触发 billDate={} channel={} taskId={} reused={}", target, channel,
                        task.taskId(), task.reused());
            } catch (ApiException e) {
                log.warn("每日对账未发起 channel={} billDate={} code={} msg={}", channel, target,
                        e.getApiCode().code(), e.getMessage());
            } catch (Exception e) {
                log.error("每日对账发起异常 channel={} billDate={}", channel, target, e);
            }
        }
    }
}
