package com.spacz.studyhall.service.support;

import java.math.BigDecimal;

/**
 * Server-computed price of one booking.
 * {@code total = baseAmount - discountAmount + platformCharges + taxes}.
 *
 * @param baseAmount     unitPrice × units
 * @param discountAmount automatic offer discount plus {@code couponDiscount}
 * @param offerId        the applied admin offer, or null
 * @param alternateOffer the offer that applies instead once a coupon is added (or, with a coupon, removed); null = none.
 *                       The same offer as now when it may be combined with coupons
 * @param couponDiscount the part of {@code discountAmount} that came from the coupon (0 without one)
 */
public record PriceBreakdown(BigDecimal unitPrice, long units, BigDecimal baseAmount, BigDecimal discountAmount,
                             Long offerId, String offerTitle, BigDecimal platformCharges, BigDecimal taxes,
                             BigDecimal total, Long couponId, String couponCode, BigDecimal couponDiscount,
                             AppliedOffer alternateOffer) {

    /** An automatic offer and what it takes off this booking. */
    public record AppliedOffer(Long id, String title, BigDecimal discount) {
    }

    /** A price without a coupon. */
    public PriceBreakdown(BigDecimal unitPrice, long units, BigDecimal baseAmount, BigDecimal discountAmount,
                          Long offerId, String offerTitle, BigDecimal platformCharges, BigDecimal taxes,
                          BigDecimal total) {
        this(unitPrice, units, baseAmount, discountAmount, offerId, offerTitle, platformCharges, taxes, total,
                null, null, BigDecimal.ZERO, null);
    }

    /** The offer behind the part of the discount that is not the coupon's, or null. */
    public AppliedOffer offer() {
        return offerId == null ? null : new AppliedOffer(offerId, offerTitle, discountAmount.subtract(couponDiscount));
    }

    /** The automatic offer given up for the coupon, or null. */
    public String replacedOfferTitle() {
        return couponId != null && alternateOffer != null && !alternateOffer.id().equals(offerId) ? alternateOffer.title() : null;
    }

    /** The seat price left after the discounts, before charges and taxes. */
    public BigDecimal net() {
        return baseAmount.subtract(discountAmount);
    }
}
