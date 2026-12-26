package com.spacz.studyhall.client.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A live offer from admin-service ({@code GET /internal/offers/live}).
 *
 * @param discountType   PERCENTAGE or FLAT
 * @param applicablePlan ANY, DAILY or MONTHLY
 * @param couponStackingAllowed an admin explicitly allowed coupons on top of this offer (absent = false)
 */
public record OfferDto(Long id, String title, String discountType, BigDecimal discountValue, BigDecimal maxDiscount,
                       BigDecimal minBookingAmount, String applicablePlan, boolean firstBookingOnly, Instant startAt,
                       Instant endAt, String targetType, java.util.List<Long> targetIds,
                       boolean couponStackingAllowed) {

    /**
     * Who the offer is for. ALL_USERS (or no target, for offers created before targeting): every booking;
     * STUDY_HALLS: bookings at the listed halls; VENDORS: bookings at halls of the listed vendors;
     * USERS: bookings by the listed students.
     */
    public boolean targets(Long userId, Long studyHallId, Long vendorId) {
        if (targetType == null || "ALL_USERS".equals(targetType)) return true;
        java.util.List<Long> ids = targetIds == null ? java.util.List.of() : targetIds;
        return switch (targetType) {
            case "STUDY_HALLS" -> ids.contains(studyHallId);
            case "VENDORS" -> ids.contains(vendorId);
            case "USERS" -> ids.contains(userId);
            default -> false;
        };
    }
}
