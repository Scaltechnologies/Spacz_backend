package com.spacz.studyhall.dto.booking;

import com.spacz.studyhall.entity.BookingPlan;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

/**
 * Several seats in one checkout (the student and friends): same hall, dates and plan for every seat.
 * Each seat becomes its own booking, all created together or not at all, and paid with one payment.
 */
@Schema(description = "Book 2 to 10 seats together. Same date rules as POST /api/bookings.")
public record CreateGroupBookingRequest(
        @Schema(example = "1") @NotNull Long studyHallId,
        @Schema(example = "[7, 8, 9]") @NotNull @Size(min = 2, max = MAX_SEATS) List<@NotNull Long> seatIds,
        @Schema(description = "Defaults to DAILY") BookingPlan plan,
        @Schema(example = "2026-10-01") @NotNull LocalDate startDate,
        @Schema(example = "2026-10-03", description = "Required for DAILY, ignored for MONTHLY") LocalDate endDate,
        @Schema(example = "1", description = "Required for MONTHLY") @Min(1) @Max(12) Integer months,
        @Schema(description = "Exam the student is preparing for (optional)") Long programId,
        @Schema(description = "Coupon to apply (optional); validated and priced on the server") @Size(max = 30) String couponCode) {

    /** Most seats one student can book in a single checkout. */
    public static final int MAX_SEATS = 10;

    /** The same booking for one seat (validation and pricing are shared with single bookings). */
    public CreateBookingRequest forSeat(Long seatId) {
        return new CreateBookingRequest(studyHallId, seatId, plan, startDate, endDate, months, programId, couponCode);
    }

    @AssertTrue(message = "each seat may be chosen only once")
    @Schema(hidden = true)
    public boolean isSeatsDistinct() {
        return seatIds == null || new HashSet<>(seatIds).size() == seatIds.size();
    }

    @AssertTrue(message = "DAILY bookings need endDate (not before startDate); MONTHLY bookings need months")
    @Schema(hidden = true)
    public boolean isRangeValid() {
        return forSeat(null).isRangeValid();
    }
}
