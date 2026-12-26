package com.spacz.studyhall.controller;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.dto.booking.BookingQuoteResponse;
import com.spacz.studyhall.dto.booking.BookingResponse;
import com.spacz.studyhall.dto.booking.AdminConfirmBookingRequest;
import com.spacz.studyhall.dto.booking.CancelBookingRequest;
import com.spacz.studyhall.dto.booking.CreateBookingRequest;
import com.spacz.studyhall.dto.booking.CreateGroupBookingRequest;
import com.spacz.studyhall.dto.booking.GroupQuoteResponse;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.history.HistoryService;
import com.spacz.studyhall.history.HistoryViews.BookingHistory;
import com.spacz.studyhall.payment.dto.PaymentResponse;
import com.spacz.studyhall.payment.enums.PaymentErrorCode;
import com.spacz.studyhall.payment.enums.PaymentStatus;
import com.spacz.studyhall.payment.exception.PaymentException;
import com.spacz.studyhall.payment.service.PaymentService;
import com.spacz.studyhall.security.AuthenticatedUser;
import lombok.extern.slf4j.Slf4j;
import com.spacz.studyhall.service.BookingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api/bookings")
@RequiredArgsConstructor
@Tag(name = "Bookings", description = "A student's seat bookings (DAILY or MONTHLY)")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@ApiErrorResponses
public class BookingController {

    private final BookingService bookingService;
    private final PaymentService paymentService;
    private final HistoryService historyService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Book a seat",
            description = "Creates a PENDING booking that holds the seat for 10 minutes; pay for it via POST /api/payments "
                    + "(the booking is confirmed when the payment succeeds). "
                    + "The price is computed on the server; 409 SEAT_UNAVAILABLE when someone else got the seat.")
    public BookingResponse create(@AuthenticationPrincipal AuthenticatedUser user,
                                  @Valid @RequestBody CreateBookingRequest request) {
        return bookingService.create(user.userId(), request);
    }

    @PostMapping("/quote")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Price a prospective booking",
            description = "Same body and validation as POST /api/bookings, without holding the seat. Returns base amount, "
                    + "the best applicable admin offer's discount, platform charges, taxes and total, all computed on the "
                    + "server. 409 SEAT_UNAVAILABLE / DUPLICATE_BOOKING and 422 errors as for booking.")
    public BookingQuoteResponse quote(@AuthenticationPrincipal AuthenticatedUser user,
                                      @Valid @RequestBody CreateBookingRequest request) {
        return bookingService.quote(user.userId(), request);
    }

    @PostMapping("/group")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Book several seats together (yourself and friends)",
            description = "2 to 10 seats of one hall for the same dates and plan. Creates one PENDING booking per seat, "
                    + "all or none, holding every seat for 10 minutes; one POST /api/payments (with any seat's booking "
                    + "ID) pays for all of them. 409 SEAT_UNAVAILABLE names the seats someone else holds; "
                    + "409 DUPLICATE_BOOKING when you already have a booking in this hall for these dates.")
    public BookingResponse createGroup(@AuthenticationPrincipal AuthenticatedUser user,
                                       @Valid @RequestBody CreateGroupBookingRequest request) {
        return bookingService.createGroup(user.userId(), request);
    }

    @PostMapping("/group/quote")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Price several seats booked together",
            description = "Same body and validation as POST /api/bookings/group, without holding any seat: the price "
                    + "of each seat and the total the single payment will charge.")
    public GroupQuoteResponse quoteGroup(@AuthenticationPrincipal AuthenticatedUser user,
                                         @Valid @RequestBody CreateGroupBookingRequest request) {
        return bookingService.quoteGroup(user.userId(), request);
    }

    @PutMapping("/{id}/coupon")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Apply a coupon to my held booking (replaces the current one)",
            description = "Only while the seat is held and no payment is open. Returns the booking with its new price. "
                    + "422 COUPON_* explains why a code can't be used; 409 PAYMENT_ALREADY_PROCESSING.")
    public BookingResponse applyCoupon(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long id,
                                       @Valid @RequestBody ApplyCouponRequest request) {
        return bookingService.changeCoupon(user.userId(), id, request.code());
    }

    @DeleteMapping("/{id}/coupon")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Remove the coupon from my held booking")
    public BookingResponse removeCoupon(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long id) {
        return bookingService.changeCoupon(user.userId(), id, null);
    }

    public record ApplyCouponRequest(@NotBlank @Size(max = 30) String code) {
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "My bookings (history), newest first")
    public PageResponse<BookingResponse> mine(@AuthenticationPrincipal AuthenticatedUser user,
                                              @RequestParam(required = false) BookingStatus status,
                                              @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        return bookingService.myBookings(user.userId(), status, pageable);
    }

    @GetMapping("/{id}")
    @Operation(summary = "One booking (its student, the hall's vendor, or ADMIN)")
    public BookingResponse get(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long id) {
        return bookingService.get(caller, id);
    }

    @GetMapping("/{id}/history")
    @Operation(summary = "A booking's full history (its student, the hall's vendor, or ADMIN)",
            description = "Every status change (who, when, why), every payment of the booking whatever its outcome, "
                    + "and the money ledger entries (payment received, refunds), oldest first.")
    public BookingHistory history(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long id) {
        return historyService.bookingHistory(caller, id);
    }

    /**
     * Students never confirm their own bookings: a booking becomes CONFIRMED only through a successful
     * payment (/api/payments). This endpoint is an ADMIN manual override (e.g. paid outside the app).
     */
    @PostMapping("/{id}/confirm")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "ADMIN only: confirm a PENDING booking without an in-app payment (manual override)",
            description = "Students pay via POST /api/payments; the booking is confirmed when the payment succeeds.")
    public BookingResponse confirm(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                                   @Valid @RequestBody(required = false) AdminConfirmBookingRequest request) {
        BookingResponse response = bookingService.confirmByAdmin(admin.userId(), id,
                request == null ? null : request.reason());
        log.info("Admin {} manually confirmed booking {}", admin.userId(), id);
        return response;
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Cancel a booking (PENDING, or CONFIRMED before its start date)",
            description = "Cancelling a PENDING booking first cancels its open payment (the gateway is asked first). "
                    + "409 PAYMENT_ALREADY_SUCCESSFUL if that payment had in fact gone through: the booking is now "
                    + "CONFIRMED; cancel again to cancel the confirmed booking.")
    public BookingResponse cancel(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long id,
                                  @Valid @RequestBody(required = false) CancelBookingRequest request) {
        // Separate, committed step (payment lock first, like every payment path) before the booking changes.
        PaymentResponse payment = paymentService.cancelOpenPaymentForBooking(id, user.userId());
        if (payment != null && payment.status() == PaymentStatus.SUCCESS) {
            throw new PaymentException(PaymentErrorCode.PAYMENT_ALREADY_SUCCESSFUL,
                    "Your payment for this booking went through, so the booking is now confirmed. "
                            + "Cancel again if you still want to cancel it.");
        }
        return bookingService.cancel(user.userId(), id, request == null ? null : request.reason());
    }
}
