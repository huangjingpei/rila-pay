package com.graddu.rilapay.domain.service;

import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.repository.PaymentOrderRepository;
import com.graddu.rilapay.common.ApiCode;
import com.graddu.rilapay.common.ApiException;
import com.graddu.rilapay.common.Metrics;
import org.springframework.stereotype.Service;

/**
 * 订单归属校验（防越权）：支付查询/关单/同步与退款都必须确认调用方与订单的关系。
 * 归属标识沿用 02 §1.2 已有的可选请求头 {@code X-App-Id} 与订单 {@code appId} 字段，不新增对外字段。
 *
 * <p>规则：订单已绑定 appId → 调用方必须一致（否则 40001 + 告警）；
 * 订单未绑定 → 首次带 X-App-Id 的调用方完成绑定（写库），后续越权可拦截。</p>
 *
 * <p>限制：不传该头时无法判定归属，保持 02 的向后兼容行为（header 为可选）。
 * 若要强制，需要把 {@code X-App-Id} 升级为必填并给每个接入方发凭据，这属于接口契约变更，已登记在 03。</p>
 */
@Service
public class OrderAccessGuard {

    private final PaymentOrderRepository paymentRepository;
    private final AlertService alertService;

    public OrderAccessGuard(PaymentOrderRepository paymentRepository, AlertService alertService) {
        this.paymentRepository = paymentRepository;
        this.alertService = alertService;
    }

    public void verify(PaymentOrder order, String callerAppId, String action) {
        if (callerAppId == null || callerAppId.isBlank()) {
            return;
        }
        String bound = order.getAppId();
        if (bound == null || bound.isBlank()) {
            order.setAppId(callerAppId.trim());
            paymentRepository.save(order);
            return;
        }
        if (!bound.equals(callerAppId.trim())) {
            Metrics.inc(Metrics.SECURITY_FORBIDDEN);
            alertService.alert("ORDER_OWNERSHIP_VIOLATION", AlertService.ERROR, order.getOutTradeNo(),
                    "订单归属校验失败（疑似越权）",
                    AlertService.detail("boundAppId", bound, "callerAppId", callerAppId, "action", action));
            throw new ApiException(ApiCode.UNAUTHORIZED, "无权操作该订单");
        }
    }
}
