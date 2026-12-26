package com.spacz.studyhall.dto.booking;

import com.spacz.studyhall.entity.BookingPlan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Price of a multi-seat booking, computed exactly as {@code POST /api/bookings/group} would: one quote per seat
 * (seats in different blocks can have different prices) and the totals the single payment will charge.
 */
public record GroupQuoteResponse(Long studyHallId, String studyHallName, BookingPlan plan, LocalDate startDate,
                                 LocalDate endDate, long units, List<BookingQuoteResponse> seats,
                                 BigDecimal baseAmount, BigDecimal discountAmount, BigDecimal platformCharges,
                                 BigDecimal taxes, BigDecimal totalPrice, String couponCode,
                                 BigDecimal couponDiscount) {
}
