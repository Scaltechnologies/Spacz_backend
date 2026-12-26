package com.spacz.studyhall.service.impl;

import com.spacz.studyhall.client.AdminServiceClient;
import com.spacz.studyhall.client.dto.OfferDto;
import com.spacz.studyhall.config.PricingProperties;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.exception.SpaczException;
import com.spacz.studyhall.repository.BookingRepository;
import com.spacz.studyhall.service.support.PriceBreakdown;
import com.spacz.studyhall.service.support.PriceBreakdown.AppliedOffer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The single place booking prices are computed (quote and create use the same code):
 * seat price × units, minus the best applicable live admin offer, plus platform fee and tax.
 * A coupon is combined only with offers an admin allowed that for; otherwise it takes the place of the offer.
 * If admin-service is unreachable the booking is priced without an offer rather than failing.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BookingPricing {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final AdminServiceClient adminServiceClient;
    private final BookingRepository bookingRepository;
    private final PricingProperties properties;

    /** {@code studyHallId} / {@code vendorId}: the hall being booked, for offers targeted at halls or vendors. */
    public PriceBreakdown price(Long userId, Long studyHallId, Long vendorId, BookingPlan plan, LocalDate startDate,
                                LocalDate endDate, BigDecimal unitPrice, Instant now) {
        return price(userId, studyHallId, vendorId, plan, startDate, endDate, unitPrice, now, true);
    }

    /**
     * {@code firstBookingOffers = false} for the 2nd..nth seat of a multi-seat booking: a first-booking-only offer
     * discounts one seat, never every seat booked at once.
     */
    public PriceBreakdown price(Long userId, Long studyHallId, Long vendorId, BookingPlan plan, LocalDate startDate,
                                LocalDate endDate, BigDecimal unitPrice, Instant now, boolean firstBookingOffers) {
        long units = Booking.units(plan, startDate, endDate);
        BigDecimal base = money(unitPrice.multiply(BigDecimal.valueOf(units)));

        AppliedOffer best = null;
        AppliedOffer bestWithCoupon = null; // among the offers an admin allowed to be combined with coupons
        Boolean hasPriorBooking = null;
        for (OfferDto offer : liveOffers()) {
            if (!appliesTo(offer, plan, base, now) || !offer.targets(userId, studyHallId, vendorId)) {
                continue;
            }
            if (offer.firstBookingOnly()) {
                if (!firstBookingOffers) {
                    continue;
                }
                if (hasPriorBooking == null) {
                    hasPriorBooking = bookingRepository.existsByUserIdAndStatusIn(userId,
                            List.of(BookingStatus.CONFIRMED, BookingStatus.COMPLETED));
                }
                if (hasPriorBooking) {
                    continue;
                }
            }
            BigDecimal candidate = discountFor(offer, base);
            if (candidate.signum() > 0 && (best == null || candidate.compareTo(best.discount()) > 0)) {
                best = new AppliedOffer(offer.id(), offer.title(), candidate);
            }
            if (candidate.signum() > 0 && offer.couponStackingAllowed()
                    && (bestWithCoupon == null || candidate.compareTo(bestWithCoupon.discount()) > 0)) {
                bestWithCoupon = new AppliedOffer(offer.id(), offer.title(), candidate);
            }
        }

        return total(unitPrice, units, base, best, bestWithCoupon, money(properties.platformFee()), null, null,
                BigDecimal.ZERO);
    }

    /** The price a coupon is taken from: with the offer that may be combined with coupons, if any, instead of the best one. */
    public PriceBreakdown couponBasis(PriceBreakdown p) {
        return total(p.unitPrice(), p.units(), p.baseAmount(), p.alternateOffer(), p.offer(), p.platformCharges(),
                null, null, BigDecimal.ZERO);
    }

    /** {@code basis} (from {@link #couponBasis}) with a coupon discount on top; tax is recomputed. */
    public PriceBreakdown withCoupon(PriceBreakdown basis, Long couponId, String couponCode, BigDecimal couponDiscount) {
        return total(basis.unitPrice(), basis.units(), basis.baseAmount(), basis.offer(), basis.alternateOffer(),
                basis.platformCharges(), couponId, couponCode, couponDiscount);
    }

    /** What an existing booking costs without a coupon: its seat price and charges as booked, and the offer it had. */
    public PriceBreakdown withoutCoupon(Booking b) {
        AppliedOffer offer = b.getOfferId() == null ? null : new AppliedOffer(b.getOfferId(), b.getOfferTitle(),
                b.getDiscountAmount().subtract(b.getCouponDiscount()));
        AppliedOffer alternate = b.getAlternateOfferId() == null ? null : new AppliedOffer(b.getAlternateOfferId(),
                b.getAlternateOfferTitle(), b.getAlternateOfferDiscount());
        boolean hasCoupon = b.getCouponId() != null;
        return total(b.getUnitPrice(), b.units(), b.getBaseAmount(), hasCoupon ? alternate : offer,
                hasCoupon ? offer : alternate, b.getPlatformCharges(), null, null, BigDecimal.ZERO);
    }

    private PriceBreakdown total(BigDecimal unitPrice, long units, BigDecimal base, AppliedOffer offer,
                                 AppliedOffer alternate, BigDecimal platformFee, Long couponId, String couponCode,
                                 BigDecimal couponDiscount) {
        BigDecimal discount = (offer == null ? BigDecimal.ZERO : offer.discount()).add(couponDiscount);
        BigDecimal taxable = base.subtract(discount).add(platformFee);
        BigDecimal taxes = money(taxable.multiply(properties.taxPercent()).divide(HUNDRED, 2, RoundingMode.HALF_UP));
        return new PriceBreakdown(unitPrice, units, base, discount, offer == null ? null : offer.id(),
                offer == null ? null : offer.title(), platformFee, taxes, money(taxable.add(taxes)), couponId, couponCode,
                couponDiscount, alternate);
    }

    private List<OfferDto> liveOffers() {
        try {
            return adminServiceClient.liveOffers();
        } catch (SpaczException ex) {
            log.warn("Live offers unavailable, pricing without discount: {}", ex.getMessage());
            return List.of();
        }
    }

    private static boolean appliesTo(OfferDto offer, BookingPlan plan, BigDecimal base, Instant now) {
        if (offer.startAt() != null && now.isBefore(offer.startAt())) {
            return false;
        }
        if (offer.endAt() != null && !now.isBefore(offer.endAt())) {
            return false;
        }
        if (offer.applicablePlan() != null && !"ANY".equals(offer.applicablePlan())
                && !plan.name().equals(offer.applicablePlan())) {
            return false;
        }
        return offer.minBookingAmount() == null || base.compareTo(offer.minBookingAmount()) >= 0;
    }

    private static BigDecimal discountFor(OfferDto offer, BigDecimal base) {
        if (offer.discountValue() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal discount = "PERCENTAGE".equals(offer.discountType())
                ? base.multiply(offer.discountValue()).divide(HUNDRED, 2, RoundingMode.HALF_UP)
                : offer.discountValue();
        if (offer.maxDiscount() != null && discount.compareTo(offer.maxDiscount()) > 0) {
            discount = offer.maxDiscount();
        }
        return money(discount.min(base));
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
