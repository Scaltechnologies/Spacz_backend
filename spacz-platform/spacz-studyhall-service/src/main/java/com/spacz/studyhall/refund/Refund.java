package com.spacz.studyhall.refund;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Money going back for one booking of one payment. Changed only by {@link RefundService}, under the payment's row lock.
 * {@code maxAmount} is what may be returned at most; {@code amount} is what was approved (null until then).
 */
@Entity
@Table(name = "payment_refunds")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Refund {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Setter(AccessLevel.NONE)
    private Long id;

    /** Shown to students and support; also our key at the gateway, so a refund is never created there twice. */
    @Column(name = "refund_reference", nullable = false, unique = true, length = 20, updatable = false)
    private String refundReference;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private Long paymentId;

    @Column(name = "booking_id", nullable = false, updatable = false)
    private Long bookingId;

    @Column(name = "booking_reference", nullable = false, length = 20, updatable = false)
    private String bookingReference;

    /** Who paid, and therefore who gets the money back. */
    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "vendor_id", nullable = false, updatable = false)
    private Long vendorId;

    @Column(name = "study_hall_id", nullable = false, updatable = false)
    private Long studyHallId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private RefundSource source;

    @Setter(AccessLevel.NONE)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RefundStatus status;

    @Column(name = "paid_amount", nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal paidAmount;

    @Column(name = "max_amount", nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal maxAmount;

    @Column(precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3, updatable = false)
    @Builder.Default
    private String currency = "INR";

    /** The student's (or admin's) reason for the refund. */
    @Column(length = 500, updatable = false)
    private String reason;

    /** Internal; never shown to students or partners. */
    @Column(name = "admin_note", length = 500)
    private String adminNote;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    @Column(name = "gateway_payment_id", length = 100, updatable = false)
    private String gatewayPaymentId;

    @Column(name = "gateway_refund_id", length = 100)
    private String gatewayRefundId;

    /** Times it was handed to the gateway (1 + retries). */
    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    /** The refund job looks at it again from this moment; while a worker is talking to the gateway, its lease. */
    @Column(name = "next_check_at")
    private Instant nextCheckAt;

    @Column(name = "requested_by", updatable = false)
    private Long requestedBy;

    @Column(name = "approved_by")
    private Long approvedBy;

    @Column(name = "rejected_by")
    private Long rejectedBy;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "processing_at")
    private Instant processingAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "failed_at")
    private Instant failedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    void become(RefundStatus next) {
        if (!status.canBecome(next)) {
            throw new IllegalStateException("Illegal refund status transition " + status + " -> " + next + " for refund " + id);
        }
        status = next;
    }

    /** Everything that was paid goes back, so the gateway is asked for "the full captured amount". */
    boolean isWholePayment() {
        return source == RefundSource.SYSTEM || (amount != null && amount.compareTo(paidAmount) == 0);
    }
}
