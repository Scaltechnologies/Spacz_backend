package com.spacz.studyhall.coupon;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CouponRedemptionRepository extends JpaRepository<CouponRedemption, Long> {

    /**
     * Uses that count towards a limit: redeemed ones, and reservations whose seat hold is still alive. A lapsed hold
     * the lifecycle job has not swept yet never blocks anyone. {@code userId} null = everyone's.
     */
    @Query("""
            select count(r) from CouponRedemption r, Booking b
            where b.id = r.bookingId and r.couponId = :couponId and r.id <> :excludeId
              and (:userId is null or r.userId = :userId)
              and (r.status = com.spacz.studyhall.coupon.RedemptionStatus.REDEEMED
                   or (r.status = com.spacz.studyhall.coupon.RedemptionStatus.RESERVED
                       and b.status = com.spacz.studyhall.entity.BookingStatus.PENDING
                       and (b.holdType = com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT or b.paymentCheckPending = true or b.holdExpiresAt > :now)))""")
    long countUses(@Param("couponId") Long couponId, @Param("userId") Long userId, @Param("now") Instant now,
                   @Param("excludeId") Long excludeId);

    Optional<CouponRedemption> findFirstByBookingIdAndStatusIn(Long bookingId, Collection<RedemptionStatus> statuses);

    Optional<CouponRedemption> findFirstByBookingIdOrderByIdDesc(Long bookingId);

    boolean existsByCouponId(Long couponId);

    interface Usage {
        Long getCouponId();

        RedemptionStatus getStatus();

        long getUses();

        long getUsers();

        BigDecimal getDiscount();
    }

    @Query("""
            select r.couponId as couponId, r.status as status, count(r) as uses, count(distinct r.userId) as users,
                   sum(r.discountAmount) as discount
            from CouponRedemption r
            where r.couponId in :couponIds and (:vendorId is null or r.vendorId = :vendorId)
            group by r.couponId, r.status""")
    List<Usage> usage(@Param("couponIds") Collection<Long> couponIds, @Param("vendorId") Long vendorId);

    @Query("""
            select r from CouponRedemption r
            where (:couponId is null or r.couponId = :couponId)
              and (:vendorId is null or r.vendorId = :vendorId)
              and (:hallId is null or r.studyHallId = :hallId)
              and (:userId is null or r.userId = :userId)
              and (:status is null or r.status = :status)
            order by coalesce(r.redeemedAt, r.reservedAt) desc, r.id desc""")
    Page<CouponRedemption> search(@Param("couponId") Long couponId, @Param("vendorId") Long vendorId,
                                  @Param("hallId") Long studyHallId, @Param("userId") Long userId,
                                  @Param("status") RedemptionStatus status, Pageable pageable);
}
