package com.spacz.studyhall.service;

import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.dto.booking.BookingQuoteResponse;
import com.spacz.studyhall.dto.booking.BookingResponse;
import com.spacz.studyhall.dto.booking.CreateBookingRequest;
import com.spacz.studyhall.dto.booking.CreateGroupBookingRequest;
import com.spacz.studyhall.dto.booking.GroupQuoteResponse;
import com.spacz.studyhall.dto.booking.VendorBookingResponse;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.security.AuthenticatedUser;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;

public interface BookingService {

    BookingResponse create(Long userId, CreateBookingRequest request);

    /** Validates a prospective booking and returns its server-computed price without holding the seat. */
    BookingQuoteResponse quote(Long userId, CreateBookingRequest request);

    /**
     * Books several seats in one go (the student and friends): one PENDING booking per seat, all created in one
     * transaction or none, linked by a group reference and paid with one payment. Returns the primary booking
     * with the whole group in {@code group}.
     */
    BookingResponse createGroup(Long userId, CreateGroupBookingRequest request);

    /** Same validation and pricing as {@link #createGroup}, without holding any seat. */
    GroupQuoteResponse quoteGroup(Long userId, CreateGroupBookingRequest request);

    /** The booking a payment for {@code bookingId} is attached to: the group's primary booking, else itself. */
    Long paymentBookingId(Long bookingId);

    /**
     * ADMIN manual/offline override: confirms a PENDING booking without a payment (e.g. paid outside the
     * app). Students never confirm their own bookings; that happens only through a successful payment.
     */
    default BookingResponse confirmByAdmin(Long adminId, Long bookingId) {
        return confirmByAdmin(adminId, bookingId, null);
    }

    /** ADMIN manual override; {@code reason} (optional) is stored in the booking's status history. */
    BookingResponse confirmByAdmin(Long adminId, Long bookingId, String reason);

    /** Outcome of {@link #confirmAfterPayment}. */
    enum PaidConfirmation {
        CONFIRMED,
        /** Already CONFIRMED / COMPLETED (e.g. a second payment, or an earlier admin confirmation). */
        ALREADY_CONFIRMED,
        /** Cancelled, or expired and the seat (or the student's slot in the hall) was taken meanwhile. */
        SEAT_LOST,
        /** The booking's price is no longer the amount that was paid (its coupon changed after the payment started). */
        PRICE_CHANGED,
        /** The hold lapsed, its coupon use was given back, and the coupon has been used up since. */
        COUPON_UNAVAILABLE
    }

    /**
     * Called only by the payment finalize step, inside its transaction (which already holds the payment
     * row lock): confirms a PENDING booking, or revives an EXPIRED one if the seat is still free.
     * {@code actorType}/{@code actorId} (the confirming vendor for Pay at Hall, else SYSTEM) go into the
     * booking's status history.
     */
    PaidConfirmation confirmAfterPayment(Long bookingId, Long paymentId, java.math.BigDecimal paidAmount,
                                         com.spacz.studyhall.history.ActorType actorType, Long actorId);

    /** Row-locks and re-reads a booking and the seats booked with it, oldest first. Caller has a transaction. */
    java.util.List<com.spacz.studyhall.entity.Booking> lockForPayment(Long primaryBookingId);

    /** An online payment was opened: its outcome releases the seats, not the clock. */
    void holdForOnlinePayment(Long primaryBookingId, java.time.Instant until);

    /** Pay at Hall was chosen: the seats are released at {@code until} unless the hall confirms the payment. */
    void holdForPayAtHall(Long primaryBookingId, java.time.Instant until);

    /**
     * The online payment ended without success: back to the checkout hold, so the student can retry in the time left.
     * Never releases the seat itself; see {@link #releaseCheckedHold}.
     */
    void endOnlinePaymentHold(Long primaryBookingId);

    /** The gateway has just confirmed that no money is on its way: releases the seats if their hold time is over. */
    void releaseCheckedHold(Long primaryBookingId);

    /** Lapsed holds (primary booking IDs) that had an online payment and need the gateway's answer before release. */
    java.util.List<Long> findHoldsAwaitingPaymentCheck(int batchSize);

    /** The Pay at Hall time is over: releases the seats now. */
    void expirePayAtHallHold(Long primaryBookingId);

    /** Applies ({@code code}) or removes (null) the coupon of a held booking that has no open payment. */
    BookingResponse changeCoupon(Long userId, Long bookingId, String code);

    BookingResponse cancel(Long userId, Long bookingId, String reason);

    PageResponse<BookingResponse> myBookings(Long userId, BookingStatus status, Pageable pageable);

    /** Visible to the booking's user, the hall's vendor and admins; 404 for everyone else. */
    BookingResponse get(AuthenticatedUser caller, Long bookingId);

    PageResponse<VendorBookingResponse> vendorBookings(Long vendorId, Long studyHallId, BookingStatus status,
                                                      LocalDate from, LocalDate to, Pageable pageable);

    PageResponse<BookingResponse> search(Long studyHallId, Long userId, BookingStatus status, LocalDate from,
                                         LocalDate to, Pageable pageable);

    /** PENDING bookings past their hold → EXPIRED. Returns the number processed. */
    int expireHolds(int batchSize);

    /** CONFIRMED bookings that ended before today → COMPLETED. Returns the number processed. */
    int completeFinished(int batchSize);
}
