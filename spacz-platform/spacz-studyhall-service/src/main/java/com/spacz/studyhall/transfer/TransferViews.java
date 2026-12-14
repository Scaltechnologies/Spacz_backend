package com.spacz.studyhall.transfer;

import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.entity.BookingStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Requests and responses of the membership transfer endpoints. */
public final class TransferViews {

    private TransferViews() {
    }

    // ── Requests ─────────────────────────────────────────────────────────────

    @Schema(description = "The recipient's SPACZ ID as typed (spaces, dashes and case are ignored)")
    public record RecipientRequest(@NotBlank @Size(max = 20) @Schema(example = "SPZ4K7QX2M") String spaczId) {
    }

    public record RejectRequest(@Size(max = 500) String reason) {
    }

    // ── Students ─────────────────────────────────────────────────────────────

    /** A verified recipient: only a short display name, never contact details. */
    public record RecipientCheck(String spaczId, @Schema(example = "Priya S.") String displayName) {
    }

    /** A transfer request as the student who made it sees it. */
    public record TransferView(Long id, String transferReference, TransferStatus status, Long bookingId,
                               String bookingReference, Long studyHallId, String studyHallName, String seatNumber,
                               BookingPlan plan, LocalDate startDate, LocalDate endDate,
                               @Schema(example = "Priya S.") String recipientName, String recipientSpaczId,
                               Instant requestedAt, Instant reviewedAt, Instant cancelledAt,
                               @Schema(description = "Set when the hall rejected it with a reason") String rejectionReason) {

        static TransferView of(BookingTransfer t) {
            Booking b = t.getBooking();
            return new TransferView(t.getId(), t.getTransferReference(), t.getStatus(), b.getId(),
                    b.getBookingReference(), b.getStudyHall().getId(), b.getStudyHall().getName(),
                    b.getSeat().getSeatNumber(), b.getPlan(), b.getStartDate(), b.getEndDate(),
                    t.getRecipientDisplayName(), t.getRecipientSpaczId(), t.getRequestedAt(), t.getReviewedAt(),
                    t.getCancelledAt(), t.getRejectionReason());
        }
    }

    /** Who handed the booking to the caller (current holder through an approved transfer). */
    public record ReceivedFrom(@Schema(example = "Rahul K.") String displayName, Instant transferredAt) {
    }

    /**
     * Transfer state of one booking for a student: whether it can be transferred now (and why not), the
     * caller's latest request on it, and who transferred it to them if it reached them that way.
     *
     * @param owner false when the caller only appears as the one who transferred it away
     */
    public record BookingTransferInfo(Long bookingId, boolean owner, boolean eligible, String ineligibleReason,
                                      TransferView latestRequest, ReceivedFrom receivedFrom) {
    }

    // ── Vendors ──────────────────────────────────────────────────────────────

    public record PartyView(Long userId, String name, String spaczId) {
    }

    /** A transfer request as the hall sees it. */
    public record VendorTransferView(Long id, String transferReference, TransferStatus status, Long bookingId,
                                     String bookingReference, BookingStatus bookingStatus, Long studyHallId,
                                     String studyHallName, Long seatId, String seatNumber, BookingPlan plan,
                                     LocalDate startDate, LocalDate endDate,
                                     @Schema(description = "Holder when the request was made") PartyView currentOwner,
                                     @Schema(description = "Who receives the booking if accepted") PartyView newOwner,
                                     Instant requestedAt, Instant reviewedAt,
                                     @Schema(description = "VENDOR or INCHARGE") String reviewedByRole,
                                     String reviewedByName, String rejectionReason, Instant cancelledAt) {

        static VendorTransferView of(BookingTransfer t) {
            Booking b = t.getBooking();
            return new VendorTransferView(t.getId(), t.getTransferReference(), t.getStatus(), b.getId(),
                    b.getBookingReference(), b.getStatus(), b.getStudyHall().getId(), b.getStudyHall().getName(),
                    b.getSeat().getId(), b.getSeat().getSeatNumber(), b.getPlan(), b.getStartDate(), b.getEndDate(),
                    new PartyView(t.getOriginalUserId(), t.getOriginalName(), t.getOriginalSpaczId()),
                    new PartyView(t.getRecipientUserId(), t.getRecipientName(), t.getRecipientSpaczId()),
                    t.getRequestedAt(), t.getReviewedAt(), t.getReviewedByRole(), t.getReviewedByName(),
                    t.getRejectionReason(), t.getCancelledAt());
        }
    }

    /** One link of a booking's ownership chain (an approved transfer). */
    public record OwnershipChange(Long transferId, String transferReference, PartyView from, PartyView to,
                                  Instant requestedAt, Instant approvedAt, String approvedByRole,
                                  String approvedByName) {

        public static OwnershipChange of(BookingTransfer t) {
            return new OwnershipChange(t.getId(), t.getTransferReference(),
                    new PartyView(t.getOriginalUserId(), t.getOriginalName(), t.getOriginalSpaczId()),
                    new PartyView(t.getRecipientUserId(), t.getRecipientName(), t.getRecipientSpaczId()),
                    t.getRequestedAt(), t.getReviewedAt(), t.getReviewedByRole(), t.getReviewedByName());
        }
    }

    /**
     * A booking's transfer record for the hall: its ownership chain (approved transfers, oldest first; the first
     * link's {@code from} is the original customer) and every request ever made on it.
     */
    public record BookingTransferHistory(Long bookingId, String bookingReference, boolean transferred,
                                         List<OwnershipChange> ownershipChain, List<VendorTransferView> requests) {
    }
}
