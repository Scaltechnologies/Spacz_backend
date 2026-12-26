package com.spacz.studyhall.dto.booking;

import com.spacz.studyhall.entity.BookingStatus;

import java.math.BigDecimal;
import java.util.List;

/**
 * The seats booked together with a booking (including itself). The amounts are what one payment for the group
 * charges: the sum over the seats still part of it (pending, confirmed or completed).
 *
 * @param primaryBookingId the booking a group payment is attached to (pay with this ID or any seat's ID)
 */
public record BookingGroupSummary(String reference, Long primaryBookingId, List<Member> seats,
                                  BigDecimal baseAmount, BigDecimal discountAmount, BigDecimal platformCharges,
                                  BigDecimal taxes, BigDecimal totalPrice, String couponCode,
                                  BigDecimal couponDiscount) {

    public record Member(Long bookingId, String bookingReference, Long seatId, String seatNumber, BookingStatus status,
                         BigDecimal unitPrice, BigDecimal totalPrice) {
    }
}
