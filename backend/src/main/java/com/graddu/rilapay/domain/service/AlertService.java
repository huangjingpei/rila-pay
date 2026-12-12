package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.common.Ids;
import com.graddu.rilapay.common.Json;
import com.graddu.rilapay.common.Metrics;
import com.graddu.rilapay.domain.entity.AlertRecord;
import com.graddu.rilapay.domain.repository.AlertRecordRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 告警出口：落库 + 日志（ERROR）双写。
 * 资金类异常（金额/币种不符、对账差异、关单后到账）必须能被运维事后查到，
 * 因此不允许只打日志；写库失败也不能反过来打断业务，所以这里吞掉持久化异常。
 */
@Slf4j
@Service
public class AlertService {

    public static final String WARN = "WARN";
    public static final String ERROR = "ERROR";
    public static final String CRITICAL = "CRITICAL";

    private final AlertRecordRepository repository;
    /** 同一类「配置缺失」告警每个实例只报一次，避免刷爆日志与告警表。 */
    private final Set<String> onceKeys = ConcurrentHashMap.newKeySet();

    public AlertService(AlertRecordRepository repository) {
        this.repository = repository;
    }

    /**
     * 写告警。用 {@code REQUIRES_NEW}：告警经常发生在「业务事务即将回滚」的路径上
     * （金额/币种不符、越权拒绝），如果跟随外层事务一起回滚，就等于「只打了日志」。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AlertRecord alert(String alertType, String severity, String outTradeNo, String summary,
                             Map<String, Object> detail) {
        Metrics.inc(Metrics.ALERT_RAISED);
        AlertRecord record = new AlertRecord();
        record.setAlertId(Ids.alertId());
        record.setAlertType(alertType);
        record.setSeverity(severity);
        record.setOutTradeNo(outTradeNo == null ? null
                : outTradeNo.substring(0, Math.min(32, outTradeNo.length())));
        record.setSummary(summary == null ? null : summary.substring(0, Math.min(255, summary.length())));
        record.setDetailJson(detail == null || detail.isEmpty() ? null : Json.toJson(detail));
        record.setCreatedAt(Instant.now());
        if (CRITICAL.equals(severity) || ERROR.equals(severity)) {
            log.error("告警[{}] type={} outTradeNo={} {}", severity, alertType, outTradeNo, summary);
        } else {
            log.warn("告警[{}] type={} outTradeNo={} {}", severity, alertType, outTradeNo, summary);
        }
        try {
            return repository.save(record);
        } catch (Exception e) {
            log.error("告警落库失败 type={} summary={}（日志已输出）", alertType, summary, e);
            return record;
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AlertRecord alert(String alertType, String severity, String outTradeNo, String summary) {
        return alert(alertType, severity, outTradeNo, summary, null);
    }

    /** 同一 key 只在首次触发时落库，用于「配置缺失」这类不需要重复上报的告警。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void alertOnce(String key, String alertType, String severity, String summary, Map<String, Object> detail) {
        if (onceKeys.add(key)) {
            alert(alertType, severity, null, summary, detail);
        }
    }

    public static Map<String, Object> detail(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    public List<AlertRecord> recent(int limit) {
        List<AlertRecord> all = repository.findTop200ByOrderByCreatedAtDesc();
        return all.size() <= limit ? all : all.subList(0, limit);
    }

    public List<AlertRecord> recentByType(String alertType) {
        return repository.findTop50ByAlertTypeOrderByCreatedAtDesc(alertType);
    }
}
