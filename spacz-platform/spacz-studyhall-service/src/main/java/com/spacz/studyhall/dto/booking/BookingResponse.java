package com.spacz.studyhall.dto.booking;

import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.entity.BookingStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * @param units     days (DAILY) or months (MONTHLY)
 * @param unitPrice price per day or per month at booking time
 * @param totalPrice baseAmount - discountAmount + platformCharges + taxes (all server-computed)
 * @param offerId    admin offer applied to the price, or null
 * @param groupReference set when this seat was booked together with others (one payment for all of them)
 */
public record BookingResponse(Long id, String bookingReference, Long userId, Long studyHallId, String studyHallName,
                              String studyHallCity, Long seatId, String seatNumber, Long programId, String programName,
                              BookingPlan plan, LocalDate startDate, LocalDate endDate, long units,
                              BigDecimal unitPrice, BigDecimal totalPrice, BookingStatus status, Instant holdExpiresAt,
                              Instant confirmedAt, Instant cancelledAt, String cancellationReason, Instant createdAt,
                              Instant updatedAt, BigDecimal baseAmount, BigDecimal discountAmount, Long offerId,
                              String offerTitle, BigDecimal platformCharges, BigDecimal taxes,
                              String groupReference, BookingGroupSummary group) {

    /** {@code group} is filled in where it is cheap to load (one booking, creation); lists carry only the reference. */
    public BookingResponse withGroup(BookingGroupSummary summary) {
        return new BookingResponse(id, bookingReference, userId, studyHallId, studyHallName, studyHallCity, seatId,
                seatNumber, programId, programName, plan, startDate, endDate, units, unitPrice, totalPrice, status,
                holdExpiresAt, confirmedAt, cancelledAt, cancellationReason, createdAt, updatedAt, baseAmount,
                discountAmount, offerId, offerTitle, platformCharges, taxes, groupReference, summary);
    }
}
