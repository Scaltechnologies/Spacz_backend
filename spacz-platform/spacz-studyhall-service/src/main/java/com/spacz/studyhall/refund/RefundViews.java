package com.spacz.studyhall.refund;

import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.payment.enums.PaymentMethod;
import com.spacz.studyhall.payment.enums.PaymentStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Request and response shapes of the refund endpoints. */
public final class RefundViews {

    private RefundViews() {
    }

    // ── Requests ─────────────────────────────────────────────────────────────

    public record CreateRefundRequest(@NotNull Long bookingId, @NotBlank @Size(max = 500) String reason) {
    }

    public record ApproveRequest(
            @Schema(description = "What to return: more than 0, at most the refund's maxAmount")
            @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amount,
            @Size(max = 500) String note, @NotNull Long adminId) {
    }

    public record RejectRequest(@NotBlank @Size(max = 500) String reason, @NotNull Long adminId) {
    }

    public record InitiateRequest(@NotNull Long bookingId,
                                  @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amount,
                                  @NotBlank @Size(max = 500) String reason, @NotNull Long adminId,
                                  @Schema(description = "Refund although the configured rules do not allow it")
                                  boolean outsideRules) {
    }

    @Schema(description = "The complete cancellation and refund rules; they apply to bookings cancelled from now on")
    public record PolicyRequest(
            @NotNull Boolean studentCancellationEnabled,
            @NotNull @Min(0) @Max(2160) Integer cancelMinNoticeHours,
            @NotNull Boolean refundRequestsEnabled,
            @NotNull @Min(0) @Max(2160) Integer refundMinNoticeHours,
            @Schema(description = "null = no limit") @Min(1) @Max(365) Integer refundRequestWindowDays,
            @NotNull Long adminId) {
    }

    public record RetryRequest(@NotNull Long adminId) {
    }

    // ── Responses ────────────────────────────────────────────────────────────

    public record Policy(boolean studentCancellationEnabled, int cancelMinNoticeHours, boolean refundRequestsEnabled,
                         int refundMinNoticeHours, Integer refundRequestWindowDays, Instant effectiveFrom,
                         Long changedBy) {

        static Policy of(CancellationPolicy p) {
            return new Policy(p.isStudentCancellationEnabled(), p.getCancelMinNoticeHours(), p.isRefundRequestsEnabled(),
                    p.getRefundMinNoticeHours(), p.getRefundRequestWindowDays(), p.getEffectiveFrom(), p.getCreatedBy());
        }
    }

    /**
     * For a confirmed booking: may the student cancel it now, and what happens to the money?
     *
     * @param message       why not, when it cannot be cancelled
     * @param refundOutlook to show before cancelling
     */
    public record Cancellation(boolean allowed, String code, String message, String refundOutlook) {
    }

    /**
     * May this booking be refunded right now?
     *
     * @param code      machine-readable reason when not eligible, else null
     * @param message   the same in words, for the student
     * @param maxAmount the most that can come back (the price paid for this seat), when eligible
     * @param refund    the booking's latest refund, if there is one
     * @param outsideRules for admins: eligible, but only as an exception to the configured rules ({@code message} says which)
     * @param cancellation for the student holding a confirmed booking, else null
     */
    public record Eligibility(Long bookingId, boolean eligible, String code, String message, BigDecimal maxAmount,
                              String currency, RefundView refund, boolean outsideRules, Cancellation cancellation) {
    }

    /** One step of the refund, without who did it or internal notes. */
    public record Step(RefundStatus status, Instant at) {
    }

    /** What the student and the hall's partner see. {@code studentName} only for partners. */
    public record RefundView(Long id, String refundReference, RefundStatus status, String statusMessage,
                             RefundSource source, Long bookingId, String bookingReference, BookingStatus bookingStatus,
                             Long studyHallId, String studyHallName, String seatNumber, LocalDate startDate,
                             LocalDate endDate, BigDecimal paidAmount, BigDecimal amount, String currency, String reason,
                             String rejectionReason, String cancellationReason, Instant cancelledAt,
                             String gatewayRefundId, String studentName, Instant requestedAt, Instant approvedAt,
                             Instant processingAt, Instant completedAt, Instant rejectedAt, Instant failedAt,
                             List<Step> history) {
    }

    /** One audit line, for admins. */
    public record AuditStep(RefundStatus fromStatus, RefundStatus toStatus, String actorType, Long actorId, String note,
                            Instant at) {
    }

    /**
     * Everything an admin needs to decide on and follow a refund.
     *
     * @param gatewayEnabled false while refunds are switched off on the server: approved refunds then wait as PENDING
     */
    public record AdminRefund(Long id, String refundReference, RefundStatus status, RefundSource source, Long bookingId,
                              String bookingReference, BookingStatus bookingStatus, Long studyHallId,
                              String studyHallName, String seatNumber, LocalDate startDate, LocalDate endDate,
                              BigDecimal bookingTotal, BigDecimal discountAmount, String couponCode,
                              BigDecimal couponDiscount, Instant bookedAt, Instant cancelledAt,
                              String cancellationReason, Long userId, String studentName, String studentPhone,
                              String studentEmail, Long vendorId, String vendorName, Long paymentId,
                              PaymentStatus paymentStatus, PaymentMethod paymentMethod, String gatewayPaymentId,
                              String gatewayRefundId, BigDecimal paidAmount, BigDecimal maxAmount, BigDecimal amount,
                              String currency, String reason, String adminNote, String rejectionReason,
                              String failureReason, int attemptCount, Long requestedBy, Long approvedBy, Long rejectedBy,
                              Instant requestedAt, Instant approvedAt, Instant processingAt, Instant completedAt,
                              Instant rejectedAt, Instant failedAt, boolean gatewayEnabled, List<AuditStep> history) {
    }

    public record StatusTotal(long count, BigDecimal amount) {
    }

    public record Summary(Map<RefundStatus, StatusTotal> byStatus, boolean gatewayEnabled) {
    }
}
