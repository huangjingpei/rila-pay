package com.graddu.rilapay.domain.repository;

import com.graddu.rilapay.domain.entity.PaymentOrder;
import com.graddu.rilapay.domain.enums.PaymentStatus;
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

public interface PaymentOrderRepository extends JpaRepository<PaymentOrder, Long>,
        JpaSpecificationExecutor<PaymentOrder> {

    Optional<PaymentOrder> findByOutTradeNo(String outTradeNo);

    /** 补偿查单每轮最多处理 100 条，按最早创建优先，避免数据量增长后一次扫全表。 */
    List<PaymentOrder> findTop100ByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(PaymentStatus status, Instant before);

    /** 超时关单每轮最多处理 100 条，按最早过期优先。 */
    List<PaymentOrder> findTop100ByStatusInAndExpireAtBeforeOrderByExpireAtAsc(Collection<PaymentStatus> statuses,
                                                                             Instant now);

    List<PaymentOrder> findByPaidAtBetween(Instant start, Instant end);

    List<PaymentOrder> findTop50ByOrderByCreatedAtDesc();

    /** 同一 IP 在窗口内的下单笔数（风险告警用，见 {@code rilapay.limit.burst-*}）。 */
    long countByClientIpAndCreatedAtAfter(String clientIp, Instant after);

    /** 状态 CAS：只有当前状态在 from 集合内才会更新，返回受影响行数。 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PaymentOrder p set p.status = :to where p.outTradeNo = :outTradeNo and p.status in :from")
    int casStatus(@Param("outTradeNo") String outTradeNo,
                  @Param("from") Collection<PaymentStatus> from,
                  @Param("to") PaymentStatus to);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PaymentOrder p set p.status = :to, p.paidAt = :paidAt, p.paidAmount = :paidAmount, "
            + "p.channelTradeNo = :channelTradeNo where p.outTradeNo = :outTradeNo and p.status in :from")
    int casPaid(@Param("outTradeNo") String outTradeNo,
                @Param("from") Collection<PaymentStatus> from,
                @Param("to") PaymentStatus to,
                @Param("paidAt") Instant paidAt,
                @Param("paidAmount") long paidAmount,
                @Param("channelTradeNo") String channelTradeNo);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PaymentOrder p set p.status = :to, p.closedAt = :closedAt, p.closeReason = :reason "
            + "where p.outTradeNo = :outTradeNo and p.status in :from")
    int casClosed(@Param("outTradeNo") String outTradeNo,
                  @Param("from") Collection<PaymentStatus> from,
                  @Param("to") PaymentStatus to,
                  @Param("closedAt") Instant closedAt,
                  @Param("reason") String reason);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PaymentOrder p set p.refundedAmount = :refundedAmount, p.status = :to "
            + "where p.outTradeNo = :outTradeNo")
    int updateRefunded(@Param("outTradeNo") String outTradeNo,
                       @Param("refundedAmount") long refundedAmount,
                       @Param("to") PaymentStatus to);

    /**
     * 退款额度预占（CAS）：只有「已占额度 + 本次 ≤ 实收」才会真正累加，返回受影响行数。
     * 并发场景下由数据库行锁 + 条件更新保证不会超退（01 §1.4 退款行 / §2.8 并发控制）。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PaymentOrder p set p.refundedAmount = p.refundedAmount + :amount "
            + "where p.outTradeNo = :outTradeNo and p.refundedAmount + :amount <= p.paidAmount")
    int reserveRefundAmount(@Param("outTradeNo") String outTradeNo, @Param("amount") long amount);


    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PaymentOrder p set p.nextAction = :nextAction, p.channelParamsJson = :paramsJson, "
            + "p.prepayCreatedAt = :prepayCreatedAt, p.channelMode = :channelMode, p.eventSequence = p.eventSequence + 1 "
            + "where p.outTradeNo = :outTradeNo")
    int updatePrepay(@Param("outTradeNo") String outTradeNo,
                     @Param("nextAction") com.graddu.rilapay.domain.enums.NextAction nextAction,
                     @Param("paramsJson") String paramsJson,
                     @Param("prepayCreatedAt") Instant prepayCreatedAt,
                     @Param("channelMode") com.graddu.rilapay.domain.enums.ChannelMode channelMode);
}
