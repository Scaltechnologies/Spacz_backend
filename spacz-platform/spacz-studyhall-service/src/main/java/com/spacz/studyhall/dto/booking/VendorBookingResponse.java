package com.spacz.studyhall.dto.booking;

import com.spacz.studyhall.dto.enrollment.StudentInfo;
import com.spacz.studyhall.transfer.TransferViews.OwnershipChange;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * A booking with the current holder's contact details ({@code student} is null when user-service is unavailable)
 * and its membership transfer record.
 *
 * @param transferred     the booking changed hands at least once (show a TRANSFERRED badge)
 * @param transferPending a transfer request is waiting for the hall
 * @param ownershipChain  approved transfers, oldest first: the first {@code from} is the original customer, the
 *                        last {@code to} the current holder; empty when never transferred
 */
public record VendorBookingResponse(BookingResponse booking, StudentInfo student,
                                    @Schema(description = "Changed hands at least once") boolean transferred,
                                    boolean transferPending,
                                    List<OwnershipChange> ownershipChain) {

    public VendorBookingResponse(BookingResponse booking, StudentInfo student) {
        this(booking, student, false, false, List.of());
    }
}
