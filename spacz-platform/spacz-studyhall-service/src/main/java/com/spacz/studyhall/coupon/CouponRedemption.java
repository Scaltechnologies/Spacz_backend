package com.spacz.studyhall.coupon;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

/** One use of a coupon on a booking (for a multi-seat booking: on its primary booking, for the whole group). */
@Entity
@Table(name = "coupon_redemptions")
@Getter @NoArgsConstructor @AllArgsConstructor @Builder
public class CouponRedemption {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "coupon_id", nullable = false, updatable = false)
    private Long couponId;

    @Column(name = "coupon_code", nullable = false, length = 30, updatable = false)
    private String couponCode;

    @Column(name = "booking_id", nullable = false, updatable = false)
    private Long bookingId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "study_hall_id", nullable = false, updatable = false)
    private Long studyHallId;

    @Column(name = "vendor_id", nullable = false, updatable = false)
    private Long vendorId;

    /** What the student would have paid without the coupon. */
    @Column(name = "original_amount", nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal originalAmount;

    @Column(name = "discount_amount", nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal discountAmount;

    /** What the student pays (after taxes and charges). */
    @Column(name = "final_amount", nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal finalAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RedemptionStatus status;

    @Column(name = "payment_id")
    private Long paymentId;

    @Column(name = "reserved_at", nullable = false, updatable = false)
    private Instant reservedAt;

    @Column(name = "redeemed_at")
    private Instant redeemedAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "release_reason")
    private String releaseReason;

    @Version
    private Long version;

    void redeem(Long byPaymentId, Instant now) {
        status = RedemptionStatus.REDEEMED;
        paymentId = byPaymentId;
        redeemedAt = now;
        releasedAt = null;
        releaseReason = null;
    }

    void release(String reason, Instant now) {
        status = RedemptionStatus.RELEASED;
        releasedAt = now;
        releaseReason = reason;
    }
}
