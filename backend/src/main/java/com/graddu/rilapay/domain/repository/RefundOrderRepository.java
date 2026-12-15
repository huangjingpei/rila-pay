package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.RefundOrder;
import com.graddu.rilapay.domain.enums.RefundStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RefundOrderRepository extends JpaRepository<RefundOrder, Long>,
        JpaSpecificationExecutor<RefundOrder> {

    Optional<RefundOrder> findByOutRefundNo(String outRefundNo);

    List<RefundOrder> findByOutTradeNo(String outTradeNo);

    List<RefundOrder> findByOutTradeNoAndStatusIn(String outTradeNo, Collection<RefundStatus> statuses);

    /** 退款补偿查单每轮最多处理 100 条，按最早创建优先。 */
    List<RefundOrder> findTop100ByStatusInAndCreatedAtBeforeOrderByCreatedAtAsc(Collection<RefundStatus> statuses,
                                                                               Instant before);

    @Query("select coalesce(sum(r.refundAmount), 0) from RefundOrder r where r.outTradeNo = :outTradeNo and r.status in :statuses")
    long sumRefundAmount(@Param("outTradeNo") String outTradeNo,
                         @Param("statuses") Collection<RefundStatus> statuses);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefundOrder r set r.status = :to, r.channelRefundNo = :channelRefundNo, r.refundedAt = :refundedAt "
            + "where r.outRefundNo = :outRefundNo")
    int finish(@Param("outRefundNo") String outRefundNo,
               @Param("to") RefundStatus to,
               @Param("channelRefundNo") String channelRefundNo,
               @Param("refundedAt") Instant refundedAt);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefundOrder r set r.status = :to, r.failCode = :failCode, r.channelRefundNo = :channelRefundNo "
            + "where r.outRefundNo = :outRefundNo")
    int fail(@Param("outRefundNo") String outRefundNo,
             @Param("to") RefundStatus to,
             @Param("failCode") String failCode,
             @Param("channelRefundNo") String channelRefundNo);

    /** 状态 CAS：退款回调可能比渠道响应先到，落状态时必须比对当前状态，避免把回调结果覆盖回去。 */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefundOrder r set r.status = :to, r.channelRefundNo = :channelRefundNo "
            + "where r.outRefundNo = :outRefundNo and r.status in :from")
    int casStatus(@Param("outRefundNo") String outRefundNo,
                  @Param("from") Collection<RefundStatus> from,
                  @Param("to") RefundStatus to,
                  @Param("channelRefundNo") String channelRefundNo);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefundOrder r set r.status = :to, r.attemptCount = r.attemptCount + 1, r.lastAttemptAt = :now "
            + "where r.outRefundNo = :outRefundNo and r.status in :from")
    int casAttempt(@Param("outRefundNo") String outRefundNo,
                   @Param("from") Collection<RefundStatus> from,
                   @Param("to") RefundStatus to,
                   @Param("now") Instant now);
}
