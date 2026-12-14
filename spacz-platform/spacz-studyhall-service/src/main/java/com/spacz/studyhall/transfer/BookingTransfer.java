package com.spacz.studyhall.transfer;

import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.exception.ConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

/**
 * A request to hand a confirmed booking (seat membership) from its holder to another registered student,
 * decided by the hall. Rows are never deleted: the APPROVED ones of a booking, in order, are its ownership chain.
 * Names and SPACZ IDs are kept as they were at request time so the record stays readable for good.
 */
@Entity
@Table(name = "booking_transfers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BookingTransfer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transfer_reference", nullable = false, unique = true, length = 20, updatable = false)
    private String transferReference;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id", nullable = false, updatable = false)
    private Booking booking;

    @Column(name = "study_hall_id", nullable = false, updatable = false)
    private Long studyHallId;

    @Column(name = "seat_id", nullable = false, updatable = false)
    private Long seatId;

    /** The hall owner's account ID (vendor). */
    @Column(name = "vendor_id", nullable = false, updatable = false)
    private Long vendorId;

    @Column(name = "original_user_id", nullable = false, updatable = false)
    private Long originalUserId;

    @Column(name = "original_name", length = 120, updatable = false)
    private String originalName;

    @Column(name = "original_display_name", length = 120, updatable = false)
    private String originalDisplayName;

    @Column(name = "original_spacz_id", length = 10, updatable = false)
    private String originalSpaczId;

    @Column(name = "recipient_user_id", nullable = false, updatable = false)
    private Long recipientUserId;

    @Column(name = "recipient_name", length = 120, updatable = false)
    private String recipientName;

    @Column(name = "recipient_display_name", length = 120, updatable = false)
    private String recipientDisplayName;

    @Column(name = "recipient_spacz_id", nullable = false, length = 10, updatable = false)
    private String recipientSpaczId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransferStatus status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    /** Account that accepted/rejected it: the owner's, or the incharge's own account. */
    @Column(name = "reviewed_by_id")
    private Long reviewedById;

    /** VENDOR or INCHARGE. */
    @Column(name = "reviewed_by_role", length = 20)
    private String reviewedByRole;

    @Column(name = "reviewed_by_name", length = 160)
    private String reviewedByName;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    /** Party snapshot: account ID, full name, short display name, SPACZ ID. */
    public record Party(Long userId, String name, String displayName, String spaczId) {
    }

    public static BookingTransfer request(String reference, Booking booking, Party original, Party recipient,
                                          Instant now) {
        BookingTransfer t = new BookingTransfer();
        t.transferReference = reference;
        t.booking = booking;
        t.studyHallId = booking.getStudyHall().getId();
        t.seatId = booking.getSeat().getId();
        t.vendorId = booking.getStudyHall().getVendor().getVendorId();
        t.originalUserId = original.userId();
        t.originalName = original.name();
        t.originalDisplayName = original.displayName();
        t.originalSpaczId = original.spaczId();
        t.recipientUserId = recipient.userId();
        t.recipientName = recipient.name();
        t.recipientDisplayName = recipient.displayName();
        t.recipientSpaczId = recipient.spaczId();
        t.status = TransferStatus.PENDING;
        t.requestedAt = now;
        return t;
    }

    public boolean isPending() {
        return status == TransferStatus.PENDING;
    }

    public void approve(Instant now, Long reviewerId, String reviewerRole, String reviewerName) {
        requirePending();
        status = TransferStatus.APPROVED;
        reviewedAt = now;
        reviewedById = reviewerId;
        reviewedByRole = reviewerRole;
        reviewedByName = reviewerName;
    }

    public void reject(Instant now, Long reviewerId, String reviewerRole, String reviewerName, String reason) {
        requirePending();
        status = TransferStatus.REJECTED;
        reviewedAt = now;
        reviewedById = reviewerId;
        reviewedByRole = reviewerRole;
        reviewedByName = reviewerName;
        rejectionReason = reason;
    }

    public void cancel(Instant now) {
        requirePending();
        status = TransferStatus.CANCELLED;
        cancelledAt = now;
    }

    private void requirePending() {
        if (status != TransferStatus.PENDING) {
            throw new ConflictException("TRANSFER_ALREADY_PROCESSED",
                    "This transfer request was already " + status.name().toLowerCase(java.util.Locale.ROOT));
        }
    }
}
