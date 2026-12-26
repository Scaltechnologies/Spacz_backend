package com.spacz.studyhall.coupon;

import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.entity.HoldType;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.history.BookingStatusChangedEvent;
import com.spacz.studyhall.service.impl.BookingPricing;
import com.spacz.studyhall.service.support.PriceBreakdown;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Applies coupons to booking prices and tracks their use. A use follows the booking, never the payment attempts:
 * <pre>
 *   coupon applied to a held booking ........ RESERVED
 *   booking CONFIRMED (payment verified) .... REDEEMED   (exactly once; a later cancellation / refund keeps it used)
 *   hold expired / unpaid booking cancelled . RELEASED   (opening, closing or failing a checkout changes nothing)
 * </pre>
 * Limits are checked under the coupon's row lock against redeemed uses plus reservations with a live seat hold, so
 * concurrent students can never exceed them. The coupon lock is always the last lock taken.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponService {

    /** The least a booking can cost after a coupon: online payments need at least Rs.1. */
    static final BigDecimal MIN_PAYABLE = new BigDecimal("1.00");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final List<RedemptionStatus> LIVE = List.of(RedemptionStatus.RESERVED, RedemptionStatus.REDEEMED);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH);

    private final CouponRepository coupons;
    private final CouponRedemptionRepository redemptions;
    private final BookingPricing pricing;
    private final CouponNotifier notifier;
    private final com.spacz.studyhall.config.BookingProperties bookingProperties;
    private final Clock clock;

    /** A validated coupon with the new price of every seat. */
    public record Applied(Coupon coupon, BigDecimal discount, List<PriceBreakdown> prices, BigDecimal priceBeforeCoupon) {
    }

    /** What is being booked. {@code prices}: one per seat, before the coupon. */
    public record Basket(Long userId, Long studyHallId, BookingPlan plan, List<PriceBreakdown> prices) {
    }

    /** For a quote: full validation, nothing is reserved. */
    @Transactional(readOnly = true)
    public Applied preview(String code, Basket basket, Instant now) {
        return apply(coupons.findByCode(normalize(code)).orElseThrow(CouponService::invalid), basket, now);
    }

    /** For a booking being created or changed: same validation under the coupon's row lock (held until commit). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Applied lockAndApply(String code, Basket basket, Instant now) {
        return apply(coupons.findByCodeForUpdate(normalize(code)).orElseThrow(CouponService::invalid), basket, now);
    }

    /** Takes one use for the (saved) booking. The caller got {@code applied} from {@link #lockAndApply}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(Applied applied, Booking primary, Instant now) {
        BigDecimal total = applied.prices().stream().map(PriceBreakdown::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        redemptions.saveAndFlush(CouponRedemption.builder()
                .couponId(applied.coupon().getId()).couponCode(applied.coupon().getCode())
                .bookingId(primary.getId()).userId(primary.getUserId())
                .studyHallId(primary.getStudyHall().getId())
                .vendorId(primary.getStudyHall().getVendor().getVendorId())
                .originalAmount(applied.priceBeforeCoupon())
                .discountAmount(applied.discount()).finalAmount(total)
                .status(RedemptionStatus.RESERVED).reservedAt(now)
                .build());
        log.info("Coupon {} reserved for booking {} (discount {})", applied.coupon().getCode(), primary.getId(), applied.discount());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void release(Long bookingId, String reason) {
        redemptions.findFirstByBookingIdAndStatusIn(bookingId, List.of(RedemptionStatus.RESERVED)).ifPresent(r -> {
            r.release(reason, clock.instant());
            redemptions.saveAndFlush(r);
        });
    }

    /**
     * May a paid booking still be confirmed at its coupon price? Yes while its reservation is alive. If the hold had
     * lapsed before the money arrived, the use was given back and has to be available again: otherwise the limit
     * would be exceeded, so the caller refunds the payment instead.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean canStillRedeem(Booking booking, Instant now) {
        CouponRedemption redemption = redemptions.findFirstByBookingIdOrderByIdDesc(booking.getId()).orElse(null);
        if (redemption == null || booking.getCouponId() == null || redemption.getStatus() == RedemptionStatus.REDEEMED) {
            return true;
        }
        boolean holdAlive = booking.getStatus() == BookingStatus.PENDING
                && (booking.getHoldType() == HoldType.ONLINE_PAYMENT || booking.isPaymentCheckPending() || !booking.isHoldExpired(now));
        if (redemption.getStatus() == RedemptionStatus.RESERVED && holdAlive) {
            return true;
        }
        Coupon coupon = coupons.findByIdForUpdate(redemption.getCouponId()).orElseThrow(CouponService::invalid);
        return withinLimit(coupon.getTotalUsageLimit(), redemptions.countUses(coupon.getId(), null, now, redemption.getId()))
                && withinLimit(coupon.getPerUserLimit(),
                redemptions.countUses(coupon.getId(), redemption.getUserId(), now, redemption.getId()));
    }

    /** Runs inside the transaction that changes the booking, so the coupon use commits or rolls back with it. */
    @EventListener
    public void onBookingStatusChanged(BookingStatusChangedEvent event) {
        if (event.toStatus() == BookingStatus.CONFIRMED) {
            redemptions.findFirstByBookingIdOrderByIdDesc(event.bookingId())
                    .filter(r -> r.getStatus() != RedemptionStatus.REDEEMED && !wasRemoved(r))
                    .ifPresent(r -> {
                        r.redeem(event.paymentId(), clock.instant());
                        redemptions.saveAndFlush(r);
                        notifier.redeemed(r);
                    });
        } else if (event.fromStatus() == BookingStatus.PENDING && event.toStatus() == BookingStatus.EXPIRED) {
            release(event.bookingId(), "Seat hold expired without payment");
        } else if (event.fromStatus() == BookingStatus.PENDING && event.toStatus() == BookingStatus.CANCELLED) {
            release(event.bookingId(), "Booking cancelled before payment");
        }
    }

    public static final String REMOVED = "Removed by the student";

    private static boolean wasRemoved(CouponRedemption r) {
        return r.getStatus() == RedemptionStatus.RELEASED && REMOVED.equals(r.getReleaseReason());
    }

    // ── Rules ───────────────────────────────────────────────────────────────────────────────────────

    private Applied apply(Coupon coupon, Basket basket, Instant now) {
        requireUsable(coupon, basket.userId(), basket.studyHallId(), basket.plan(), sum(basket.prices()), now);
        List<PriceBreakdown> basis = basket.prices().stream().map(pricing::couponBasis).toList();
        BigDecimal net = net(basis);
        BigDecimal discount = discountFor(coupon, net);
        if (discount.signum() <= 0) {
            throw new BusinessRuleException("COUPON_NOT_APPLICABLE", "This coupon gives no discount on this booking");
        }
        // An offer that may not be combined with coupons is given up for this one, but never at the student's cost.
        if (net.subtract(discount).compareTo(net(basket.prices())) >= 0) {
            throw new BusinessRuleException("COUPON_NOT_COMBINABLE", "This coupon cannot be combined with the offer already "
                    + "on this booking, and the offer saves you at least as much");
        }
        return new Applied(coupon, discount, allocate(coupon, discount, basis, net),
                basis.stream().map(PriceBreakdown::total).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    /** Throws with a code and a message the student can act on. {@code amount}: seat price before any discount. */
    void requireUsable(Coupon coupon, Long userId, Long studyHallId, BookingPlan plan, BigDecimal amount, Instant now) {
        if (coupon.isArchived()) {
            throw invalid();
        }
        if (coupon.isExpired(now)) {
            throw new BusinessRuleException("COUPON_EXPIRED", "This coupon expired on " + at(coupon.getExpiresAt()));
        }
        if (!coupon.isActive()) {
            throw new BusinessRuleException("COUPON_INACTIVE", "This coupon is not active right now");
        }
        if (!coupon.isStarted(now)) {
            throw new BusinessRuleException("COUPON_NOT_STARTED", "This coupon can be used from " + at(coupon.getStartsAt()));
        }
        if (studyHallId != null && !coupon.appliesToHall(studyHallId)) {
            throw new BusinessRuleException("COUPON_HALL_NOT_ELIGIBLE", "This coupon is not valid at this study hall");
        }
        if (plan != null && !coupon.appliesToPlan(plan)) {
            throw new BusinessRuleException("COUPON_PLAN_NOT_ELIGIBLE", "This coupon is only valid for "
                    + coupon.getApplicablePlan().name().toLowerCase(Locale.ENGLISH) + " bookings");
        }
        if (amount != null && coupon.getMinBookingAmount() != null && amount.compareTo(coupon.getMinBookingAmount()) < 0) {
            throw new BusinessRuleException("COUPON_MIN_AMOUNT", "This coupon needs a booking of at least Rs."
                    + coupon.getMinBookingAmount().stripTrailingZeros().toPlainString());
        }
        if (coupon.getPerUserLimit() != null) {
            long mine = redemptions.countUses(coupon.getId(), userId, now, -1L);
            if (mine >= coupon.getPerUserLimit()) {
                throw coupon.getPerUserLimit() == 1
                        ? new BusinessRuleException("COUPON_ALREADY_USED", "You have already used this coupon, or it is applied to another booking you are paying for")
                        : new BusinessRuleException("COUPON_USER_LIMIT_REACHED", "You have used this coupon the maximum of "
                        + coupon.getPerUserLimit() + " times");
            }
        }
        if (!withinLimit(coupon.getTotalUsageLimit(), redemptions.countUses(coupon.getId(), null, now, -1L))) {
            throw new BusinessRuleException("COUPON_USAGE_LIMIT_REACHED", "This coupon has been fully used");
        }
    }

    /** On the price left after an offer it is combined with, if any; capped so that something remains to pay. */
    static BigDecimal discountFor(Coupon coupon, BigDecimal net) {
        BigDecimal discount = coupon.getDiscountType() == Coupon.DiscountType.PERCENTAGE
                ? net.multiply(coupon.getDiscountValue()).divide(HUNDRED, 2, RoundingMode.HALF_UP)
                : coupon.getDiscountValue();
        if (coupon.getMaxDiscount() != null) {
            discount = discount.min(coupon.getMaxDiscount());
        }
        return discount.min(net.subtract(MIN_PAYABLE)).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    /** Splits the discount over the seats in proportion to their price; the parts add up to it exactly. */
    private List<PriceBreakdown> allocate(Coupon coupon, BigDecimal discount, List<PriceBreakdown> prices, BigDecimal net) {
        List<BigDecimal> shares = new ArrayList<>();
        BigDecimal left = discount;
        for (PriceBreakdown price : prices) {
            BigDecimal share = discount.multiply(price.net()).divide(net, 2, RoundingMode.DOWN);
            shares.add(share);
            left = left.subtract(share);
        }
        for (int i = 0; i < prices.size() && left.signum() > 0; i++) { // rounding remainder: a few paise
            BigDecimal extra = left.min(prices.get(i).net().subtract(shares.get(i)));
            shares.set(i, shares.get(i).add(extra));
            left = left.subtract(extra);
        }
        List<PriceBreakdown> result = new ArrayList<>();
        for (int i = 0; i < prices.size(); i++) {
            result.add(pricing.withCoupon(prices.get(i), coupon.getId(), coupon.getCode(), shares.get(i)));
        }
        return result;
    }

    private static boolean withinLimit(Integer limit, long used) {
        return limit == null || used < limit;
    }

    private static BigDecimal sum(List<PriceBreakdown> prices) {
        return prices.stream().map(PriceBreakdown::baseAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal net(List<PriceBreakdown> prices) {
        return prices.stream().map(PriceBreakdown::net).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static String normalize(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ENGLISH);
    }

    private String at(Instant instant) {
        ZoneId zone = bookingProperties.zone();
        return DATE.format(instant.atZone(zone));
    }

    private static BusinessRuleException invalid() {
        return new BusinessRuleException("COUPON_INVALID", "This coupon code is not valid");
    }
}
