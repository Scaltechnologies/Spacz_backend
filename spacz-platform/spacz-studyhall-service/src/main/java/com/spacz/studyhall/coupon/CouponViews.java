package com.spacz.studyhall.coupon;

import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.entity.BookingStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Request and response shapes of the coupon endpoints. */
public final class CouponViews {

    private CouponViews() {
    }

    /** What a coupon can do right now. */
    public enum State { ACTIVE, SCHEDULED, EXPIRED, EXHAUSTED, INACTIVE, ARCHIVED }

    public record CouponRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{3,30}", message = "3 to 30 letters, digits, - or _") String code,
            @NotBlank @Size(max = 120) String title,
            @Size(max = 1000) String description,
            @NotNull Coupon.DiscountType discountType,
            @NotNull @DecimalMin("0.01") @Digits(integer = 8, fraction = 2) BigDecimal discountValue,
            @Schema(description = "Cap of a PERCENTAGE discount") @DecimalMin("0.01") @Digits(integer = 8, fraction = 2) BigDecimal maxDiscount,
            @DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal minBookingAmount,
            @NotNull Instant startsAt,
            @NotNull Instant expiresAt,
            @Schema(description = "null = unlimited") @Min(1) Integer totalUsageLimit,
            @Schema(description = "null = unlimited") @Min(1) Integer perUserLimit,
            @Schema(description = "DAILY or MONTHLY; null = both") BookingPlan applicablePlan,
            @Schema(description = "Halls it is limited to; empty = every hall") Set<@NotNull Long> studyHallIds,
            Boolean active,
            @Schema(description = "Admin making the change") Long adminId) {

        @AssertTrue(message = "a percentage discount must be at most 100")
        @Schema(hidden = true)
        public boolean isPercentageValid() {
            return discountType != Coupon.DiscountType.PERCENTAGE || discountValue == null
                    || discountValue.compareTo(BigDecimal.valueOf(100)) <= 0;
        }

        @AssertTrue(message = "the expiry must be after the start")
        @Schema(hidden = true)
        public boolean isWindowValid() {
            return startsAt == null || expiresAt == null || expiresAt.isAfter(startsAt);
        }
    }

    public record ActiveRequest(@NotNull Boolean active, Long adminId) {
    }

    public record HallRef(Long id, String name, String city) {
    }

    /**
     * @param remainingUses null = unlimited
     * @param reservedCount uses held right now by students who are paying
     */
    public record AdminCoupon(Long id, String code, String title, String description, Coupon.DiscountType discountType,
                              BigDecimal discountValue, BigDecimal maxDiscount, BigDecimal minBookingAmount,
                              Instant startsAt, Instant expiresAt, Integer totalUsageLimit, Integer perUserLimit,
                              BookingPlan applicablePlan, boolean allHalls, List<HallRef> halls, boolean active,
                              boolean archived, State state, long redeemedCount, long reservedCount, long uniqueUsers,
                              Long remainingUses, BigDecimal totalDiscount, Instant createdAt, Instant updatedAt) {
    }

    /** A partner's read-only view: {@code halls} and the usage figures cover only the partner's own halls. */
    public record VendorCoupon(Long id, String code, String title, String description, Coupon.DiscountType discountType,
                               BigDecimal discountValue, BigDecimal maxDiscount, BigDecimal minBookingAmount,
                               Instant startsAt, Instant expiresAt, BookingPlan applicablePlan, boolean allHalls,
                               List<HallRef> halls, State state, long redeemedCount, BigDecimal totalDiscount) {
    }

    /**
     * What a student sees.
     *
     * @param eligible          for this hall, plan and amount (as far as they were given) and this student
     * @param ineligibleReason  why not, in words
     * @param estimatedDiscount when an amount was given; the server recomputes it when the coupon is applied
     */
    public record StudentCoupon(Long id, String code, String title, String description,
                                Coupon.DiscountType discountType, BigDecimal discountValue, BigDecimal maxDiscount,
                                BigDecimal minBookingAmount, Instant expiresAt, BookingPlan applicablePlan,
                                boolean allHalls, boolean eligible, String ineligibleReason,
                                BigDecimal estimatedDiscount) {
    }

    /** One use of a coupon. {@code studentPhone} is only filled in for admins. */
    public record RedemptionView(Long id, Long couponId, String couponCode, RedemptionStatus status, Long bookingId,
                                 String bookingReference, BookingStatus bookingStatus, Long studyHallId,
                                 String studyHallName, Long vendorId, Long userId, String studentName,
                                 String studentPhone, BigDecimal originalAmount, BigDecimal discountAmount,
                                 BigDecimal finalAmount, Long paymentId, Instant reservedAt, Instant redeemedAt,
                                 Instant releasedAt, String releaseReason) {
    }
}
