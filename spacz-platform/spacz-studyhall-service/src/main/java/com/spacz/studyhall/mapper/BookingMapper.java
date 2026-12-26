package com.spacz.studyhall.mapper;

import com.spacz.studyhall.dto.booking.BookingGroupSummary;
import com.spacz.studyhall.dto.booking.BookingResponse;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

@Component
public class BookingMapper {

    public BookingResponse toResponse(Booking b) {
        return new BookingResponse(b.getId(), b.getBookingReference(), b.getUserId(), b.getStudyHall().getId(),
                b.getStudyHall().getName(), b.getStudyHall().getCity(), b.getSeat().getId(),
                b.getSeat().getSeatNumber(), b.getProgram() == null ? null : b.getProgram().getId(),
                b.getProgram() == null ? null : b.getProgram().getName(), b.getPlan(), b.getStartDate(),
                b.getEndDate(), b.units(), b.getUnitPrice(), b.getTotalPrice(), b.getStatus(), b.getHoldExpiresAt(),
                b.getConfirmedAt(), b.getCancelledAt(), b.getCancellationReason(), b.getCreatedAt(), b.getUpdatedAt(),
                b.getBaseAmount(), b.getDiscountAmount(), b.getOfferId(), b.getOfferTitle(), b.getPlatformCharges(),
                b.getTaxAmount(), b.getGroupReference(), null,
                b.getStatus() == BookingStatus.PENDING ? b.getHoldType() : null, b.getCouponCode(), b.getCouponDiscount(),
                b.getReplacedOfferTitle(), b.isReleaseWaitingForPaymentCheck(Instant.now()));
    }

    /** The seats of a booking group, primary (oldest) first, with the totals one group payment charges. */
    public BookingGroupSummary toGroupSummary(List<Booking> members) {
        List<Booking> sorted = members.stream().sorted(Comparator.comparing(Booking::getId)).toList();
        List<Booking> payable = sorted.stream().filter(Booking::isPartOfGroupTotal).toList();
        return new BookingGroupSummary(sorted.get(0).getGroupReference(), sorted.get(0).getId(),
                sorted.stream().map(m -> new BookingGroupSummary.Member(m.getId(), m.getBookingReference(),
                        m.getSeat().getId(), m.getSeat().getSeatNumber(), m.getStatus(), m.getUnitPrice(),
                        m.getTotalPrice())).toList(),
                sum(payable, Booking::getBaseAmount), sum(payable, Booking::getDiscountAmount),
                sum(payable, Booking::getPlatformCharges), sum(payable, Booking::getTaxAmount),
                sum(payable, Booking::getTotalPrice),
                payable.stream().map(Booking::getCouponCode).filter(Objects::nonNull).findFirst().orElse(null),
                sum(payable, Booking::getCouponDiscount));
    }

    private static BigDecimal sum(List<Booking> bookings, Function<Booking, BigDecimal> field) {
        return bookings.stream().map(field).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
