package com.spacz.studyhall.entity;

import com.spacz.studyhall.exception.BusinessRuleException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import com.spacz.studyhall.service.support.PriceBreakdown;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * A seat reservation for an inclusive date range, priced per day or per month.
 * {@code userId} is the auth-service account ID. Overlaps are prevented by a row lock in the
 * service AND a PostgreSQL exclusion constraint.
 */
@Entity
@Table(name = "bookings")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "booking_reference", nullable = false, unique = true, length = 20, updatable = false)
    private String bookingReference;

    /** The current holder. Changes only through an approved membership transfer ({@link #transferTo}). */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "study_hall_id", nullable = false, updatable = false)
    private StudyHall studyHall;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "seat_id", nullable = false, updatable = false)
    private Seat seat;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "program_id", updatable = false)
    private Program program;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    private BookingPlan plan;

    @Column(name = "start_date", nullable = false, updatable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false, updatable = false)
    private LocalDate endDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookingStatus status;

    /** Price per day (DAILY) or per month (MONTHLY) at booking time. */
    @Column(name = "unit_price", nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal unitPrice;

    @Column(name = "total_price", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalPrice;

    /** unitPrice × units, before any discount. */
    @Column(name = "base_amount", nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal baseAmount;

    @Column(name = "discount_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @Column(name = "platform_charges", nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal platformCharges = BigDecimal.ZERO;

    @Column(name = "tax_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal taxAmount = BigDecimal.ZERO;

    /** admin-service offer applied to this booking (no foreign key across services). */
    @Column(name = "offer_id")
    private Long offerId;

    @Column(name = "offer_title", length = 120)
    private String offerTitle;

    /** The offer that replaces {@code offerId} when a coupon is added or removed; see {@link PriceBreakdown}. */
    @Column(name = "alternate_offer_id")
    private Long alternateOfferId;

    @Column(name = "alternate_offer_title", length = 120)
    private String alternateOfferTitle;

    @Column(name = "alternate_offer_discount", nullable = false, precision = 12, scale = 2)
    private BigDecimal alternateOfferDiscount = BigDecimal.ZERO;

    @Column(name = "coupon_id")
    private Long couponId;

    @Column(name = "coupon_code", length = 30)
    private String couponCode;

    /** The part of {@code discountAmount} that came from the coupon; the rest is the automatic offer. */
    @Column(name = "coupon_discount", nullable = false, precision = 12, scale = 2)
    private BigDecimal couponDiscount = BigDecimal.ZERO;

    /** Why the seat of a PENDING booking is held, which decides how it is released. */
    @Enumerated(EnumType.STRING)
    @Column(name = "hold_type", nullable = false, length = 20)
    private HoldType holdType = HoldType.CHECKOUT;

    /**
     * An online payment was tried and ended without success: money may still be on its way (another method tried in
     * the same Razorpay window, a late bank answer), so the gateway is asked once more before the seat is released.
     */
    @Column(name = "payment_check_pending", nullable = false)
    private boolean paymentCheckPending;

    @Column(name = "hold_expires_at")
    private Instant holdExpiresAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancellation_reason", length = 500)
    private String cancellationReason;

    @Column(name = "legacy_booking_id", unique = true, updatable = false)
    private Long legacyBookingId;

    /** Set when several seats were booked together (one payment for all); null for a single-seat booking. */
    @Column(name = "group_reference", length = 20, updatable = false)
    private String groupReference;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    public static Booking hold(String reference, Long userId, Seat seat, Program program, BookingPlan plan,
                               LocalDate startDate, LocalDate endDate, BigDecimal unitPrice, Instant holdExpiresAt) {
        Booking booking = new Booking();
        booking.bookingReference = reference;
        booking.userId = userId;
        booking.studyHall = seat.getStudyHall();
        booking.seat = seat;
        booking.program = program;
        booking.plan = plan;
        booking.startDate = startDate;
        booking.endDate = endDate;
        booking.unitPrice = unitPrice;
        booking.totalPrice = unitPrice.multiply(BigDecimal.valueOf(units(plan, startDate, endDate)));
        booking.baseAmount = booking.totalPrice;
        booking.status = BookingStatus.PENDING;
        booking.holdExpiresAt = holdExpiresAt;
        return booking;
    }

    /** A confirmed booking migrated from the legacy system. */
    public static Booking imported(String reference, Long legacyBookingId, Long userId, Seat seat, LocalDate startDate,
                                   LocalDate endDate, BigDecimal unitPrice, Instant now) {
        Booking booking = hold(reference, userId, seat, null, BookingPlan.DAILY, startDate, endDate, unitPrice, null);
        booking.legacyBookingId = legacyBookingId;
        booking.status = BookingStatus.CONFIRMED;
        booking.confirmedAt = now;
        return booking;
    }

    /** Applies the server-computed price (offer and coupon discount, platform fee, tax) to an unpaid booking. */
    public void applyPricing(PriceBreakdown price) {
        this.baseAmount = price.baseAmount();
        this.discountAmount = price.discountAmount();
        this.platformCharges = price.platformCharges();
        this.taxAmount = price.taxes();
        this.offerId = price.offerId();
        this.offerTitle = price.offerTitle();
        PriceBreakdown.AppliedOffer alternate = price.alternateOffer();
        this.alternateOfferId = alternate == null ? null : alternate.id();
        this.alternateOfferTitle = alternate == null ? null : alternate.title();
        this.alternateOfferDiscount = alternate == null ? BigDecimal.ZERO : alternate.discount();
        this.couponId = price.couponId();
        this.couponCode = price.couponCode();
        this.couponDiscount = price.couponDiscount();
        this.totalPrice = price.total();
    }

    /** The automatic offer this booking gave up for its coupon, or null. */
    public String getReplacedOfferTitle() {
        return couponId != null && alternateOfferId != null && !alternateOfferId.equals(offerId) ? alternateOfferTitle : null;
    }

    public static long daysBetween(LocalDate startDate, LocalDate endDate) {
        return ChronoUnit.DAYS.between(startDate, endDate) + 1;
    }

    /** Days (DAILY) or whole months (MONTHLY) covered by the range. */
    public static long units(BookingPlan plan, LocalDate startDate, LocalDate endDate) {
        if (plan != BookingPlan.MONTHLY) {
            return daysBetween(startDate, endDate);
        }
        LocalDate until = endDate.plusDays(1);
        long months = ChronoUnit.MONTHS.between(startDate, until);
        // From the 29th to 31st into a shorter month (29 Dec + 2 months = 28 Feb) that counts a month too few.
        return startDate.plusMonths(months).isBefore(until) ? months + 1 : months;
    }

    public long units() {
        return units(plan, startDate, endDate);
    }

    public long days() {
        return daysBetween(startDate, endDate);
    }

    public boolean isHoldExpired(Instant now) {
        return status == BookingStatus.PENDING && holdType != HoldType.ONLINE_PAYMENT
                && holdExpiresAt != null && !holdExpiresAt.isAfter(now);
    }

    public void confirm(Instant now) {
        if (status != BookingStatus.PENDING) {
            throw new BusinessRuleException("INVALID_BOOKING_STATUS",
                    "Only PENDING bookings can be confirmed (current: " + status + ")");
        }
        if (isHoldExpired(now)) {
            throw new BusinessRuleException("BOOKING_HOLD_EXPIRED", "The seat hold has expired. Please book again.");
        }
        status = BookingStatus.CONFIRMED;
        confirmedAt = now;
        holdExpiresAt = null;
    }

    /** Links this booking to the other seats booked in the same checkout (set once, at creation). */
    public void joinGroup(String reference) {
        if (this.groupReference == null && this.id == null) {
            this.groupReference = reference;
        }
    }

    public boolean isGrouped() {
        return groupReference != null;
    }

    /** Counts towards what one payment for the group charges: seats still held, confirmed or completed. */
    public boolean isPartOfGroupTotal() {
        return status == BookingStatus.PENDING || status == BookingStatus.CONFIRMED || status == BookingStatus.COMPLETED;
    }

    /** A gateway payment was opened: from now on only that payment's outcome releases the seat, not the clock. */
    public void holdForOnlinePayment(Instant until) {
        if (status == BookingStatus.PENDING) {
            holdType = HoldType.ONLINE_PAYMENT;
            holdExpiresAt = until;
        }
    }

    /** Pay at Hall was chosen: the seat is released at {@code until} unless the hall confirms the payment first. */
    public void holdForPayAtHall(Instant until) {
        if (status == BookingStatus.PENDING) {
            holdType = HoldType.PAY_AT_HALL;
            holdExpiresAt = until;
        }
    }

    /**
     * The gateway payment ended without success: back to a checkout hold for whatever time is left of it. The student
     * may retry until then; after that the seat stays taken until the gateway has been asked again.
     */
    public void endOnlinePaymentHold() {
        if (status == BookingStatus.PENDING && holdType == HoldType.ONLINE_PAYMENT) {
            holdType = HoldType.CHECKOUT;
            paymentCheckPending = true;
        }
    }

    /** The gateway confirmed that no money is on its way: the clock may release the seat. */
    public void paymentChecked() {
        paymentCheckPending = false;
    }

    /** Hold time over, but the seat is kept until the gateway has answered. */
    public boolean isReleaseWaitingForPaymentCheck(Instant now) {
        return paymentCheckPending && isHoldExpired(now);
    }

    /**
     * Payment-driven confirmation. Unlike {@link #confirm}, it ignores hold expiry: money was already
     * captured (or the vendor confirmed cash), and the caller ({@code BookingServiceImpl#confirmAfterPayment})
     * has already verified, under the seat lock, that the seat is still free for these dates.
     */
    public void confirmAfterPayment(Instant now) {
        if (status != BookingStatus.PENDING && status != BookingStatus.EXPIRED) {
            throw new BusinessRuleException("INVALID_BOOKING_STATUS",
                    "Only PENDING or EXPIRED bookings can be confirmed by payment (current: " + status + ")");
        }
        status = BookingStatus.CONFIRMED;
        confirmedAt = now;
        holdExpiresAt = null;
    }

    public void cancel(String reason, Instant now, LocalDate today) {
        if (status != BookingStatus.PENDING && status != BookingStatus.CONFIRMED) {
            throw new BusinessRuleException("INVALID_BOOKING_STATUS", "Booking cannot be cancelled in status " + status);
        }
        if (status == BookingStatus.CONFIRMED && !startDate.isAfter(today)) {
            throw new BusinessRuleException("BOOKING_ALREADY_STARTED",
                    "A booking cannot be cancelled on or after its start date");
        }
        status = BookingStatus.CANCELLED;
        cancelledAt = now;
        cancellationReason = reason;
        holdExpiresAt = null;
    }

    /** Can this booking be handed to another student? Confirmed (paid) and not yet ended. */
    public boolean isTransferable(LocalDate today) {
        return status == BookingStatus.CONFIRMED && !endDate.isBefore(today);
    }

    /**
     * Hands the booking to another student (an approved membership transfer). Only the holder changes: seat,
     * dates, plan, prices and payment records stay exactly as they were. Caller holds the booking row lock and
     * has checked the request.
     */
    public void transferTo(Long newUserId, LocalDate today) {
        if (!isTransferable(today)) {
            throw new BusinessRuleException("TRANSFER_NOT_ELIGIBLE",
                    "Only a confirmed booking that has not ended can be transferred (current: " + status + ")");
        }
        if (newUserId == null || newUserId.equals(userId)) {
            throw new BusinessRuleException("INVALID_TRANSFER_RECIPIENT", "The booking already belongs to this student");
        }
        userId = newUserId;
    }

    public void expire() {
        if (status == BookingStatus.PENDING) {
            status = BookingStatus.EXPIRED;
        }
    }

    public void complete() {
        if (status == BookingStatus.CONFIRMED) {
            status = BookingStatus.COMPLETED;
        }
    }
}
