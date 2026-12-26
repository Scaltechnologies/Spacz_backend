package com.spacz.studyhall.refund;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RefundRepository extends JpaRepository<Refund, Long>, JpaSpecificationExecutor<Refund> {

    /** Latest first: a rejected request may be followed by a refund an admin started. */
    List<Refund> findByBookingIdOrderByIdDesc(Long bookingId);

    boolean existsByBookingIdAndUserId(Long bookingId, Long userId);

    List<Refund> findByPaymentIdOrderByIdAsc(Long paymentId);

    Optional<Refund> findByGatewayRefundId(String gatewayRefundId);

    Optional<Refund> findByRefundReference(String refundReference);

    Page<Refund> findByUserIdOrderByRequestedAtDescIdDesc(Long userId, Pageable pageable);

    @Query("""
            select r from Refund r where r.vendorId = :vendorId
              and (:hallId is null or r.studyHallId = :hallId) and (:status is null or r.status = :status)
              and (:bookingId is null or r.bookingId = :bookingId)
            order by r.requestedAt desc, r.id desc""")
    Page<Refund> findForVendor(@Param("vendorId") Long vendorId, @Param("hallId") Long studyHallId,
                               @Param("status") RefundStatus status, @Param("bookingId") Long bookingId, Pageable pageable);

    @Query("select r.id from Refund r where r.status in :statuses and r.nextCheckAt <= :now order by r.nextCheckAt, r.id")
    List<Long> findDueIds(@Param("statuses") Collection<RefundStatus> statuses, @Param("now") Instant now, Pageable pageable);

    interface StatusTotal {
        RefundStatus getStatus();

        long getRefunds();

        BigDecimal getAmount();
    }

    @Query("""
            select r.status as status, count(r) as refunds, coalesce(sum(coalesce(r.amount, r.maxAmount)), 0) as amount
            from Refund r group by r.status""")
    List<StatusTotal> totals();
}
