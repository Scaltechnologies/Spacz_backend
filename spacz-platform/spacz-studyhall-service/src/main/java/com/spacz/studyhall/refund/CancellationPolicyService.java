package com.spacz.studyhall.refund;

import com.spacz.studyhall.config.BookingProperties;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.exception.BusinessRuleException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * The cancellation and refund rules an admin configures: whether and how late students may cancel, and which
 * cancelled bookings they may ask a refund for. The rules never decide an amount; an admin does, for each refund.
 */
@Service
@RequiredArgsConstructor
public class CancellationPolicyService {

    /** What applies when nothing was ever configured: the same as the row the migration inserts. */
    private static final CancellationPolicy DEFAULT = CancellationPolicy.builder().studentCancellationEnabled(true)
            .refundRequestsEnabled(true).effectiveFrom(Instant.EPOCH).build();

    private final CancellationPolicyRepository policies;
    private final BookingProperties bookingProperties;
    private final Clock clock;

    /** Why something is not allowed: a code for the app and a sentence for the student. */
    public record Refusal(String code, String message) {
    }

    @Transactional(readOnly = true)
    public CancellationPolicy current() {
        return at(clock.instant());
    }

    @Transactional(readOnly = true)
    public CancellationPolicy at(Instant when) {
        return policies.findFirstByEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(when).orElse(DEFAULT);
    }

    @Transactional
    public CancellationPolicy change(boolean studentCancellationEnabled, int cancelMinNoticeHours,
                                     boolean refundRequestsEnabled, int refundMinNoticeHours,
                                     Integer refundRequestWindowDays, Long adminId) {
        return policies.saveAndFlush(CancellationPolicy.builder()
                .studentCancellationEnabled(studentCancellationEnabled).cancelMinNoticeHours(cancelMinNoticeHours)
                .refundRequestsEnabled(refundRequestsEnabled).refundMinNoticeHours(refundMinNoticeHours)
                .refundRequestWindowDays(refundRequestWindowDays).effectiveFrom(clock.instant()).createdBy(adminId)
                .build());
    }

    // ── Cancelling a paid booking ────────────────────────────────────────────

    /** null when the student may cancel this confirmed booking now. */
    public Refusal cancellationRefusal(Booking booking) {
        CancellationPolicy policy = current();
        if (!policy.isStudentCancellationEnabled()) {
            return new Refusal("CANCELLATION_DISABLED",
                    "Paid bookings cannot be cancelled in the app right now. Please contact SPACZ support.");
        }
        if (tooLate(booking, clock.instant(), policy.getCancelMinNoticeHours())) {
            return new Refusal("CANCELLATION_TOO_LATE", "This booking can only be cancelled at least "
                    + duration(policy.getCancelMinNoticeHours()) + " before its start date.");
        }
        return null;
    }

    public void requireCancellable(Booking booking) {
        Refusal refusal = cancellationRefusal(booking);
        if (refusal != null) {
            throw new BusinessRuleException(refusal.code(), refusal.message());
        }
    }

    // ── Asking for a refund ──────────────────────────────────────────────────

    /** The rules a cancelled booking misses, judged by the version in force when it was cancelled; null if none. */
    public Refusal refundRuleMissed(Booking booking, Instant cancelledAt) {
        Instant now = clock.instant();
        CancellationPolicy policy = at(cancelledAt);
        if (tooLate(booking, cancelledAt, policy.getRefundMinNoticeHours())) {
            return new Refusal("CANCELLED_TOO_LATE", "Refunds are only possible when a booking is cancelled at least "
                    + duration(policy.getRefundMinNoticeHours()) + " before its start date.");
        }
        Integer days = policy.getRefundRequestWindowDays();
        if (days != null && now.isAfter(cancelledAt.plus(Duration.ofDays(days)))) {
            return new Refusal("REQUEST_WINDOW_OVER", "A refund had to be requested within " + days(days)
                    + " after the cancellation.");
        }
        return null;
    }

    /** The same for a student's own request, which can also be switched off as a whole. */
    public Refusal refundRequestRefusal(Booking booking, Instant cancelledAt) {
        return current().isRefundRequestsEnabled() ? refundRuleMissed(booking, cancelledAt)
                : new Refusal("REFUND_REQUESTS_DISABLED",
                "Refund requests are not open in the app right now. Please contact SPACZ support.");
    }

    /** What a student should know about the money before cancelling an online payment. */
    public String refundOutlook(Booking booking) {
        Refusal refusal = refundRequestRefusal(booking, clock.instant());
        if (refusal != null) {
            return "If you cancel now, you cannot request a refund. " + refusal.message();
        }
        Integer days = current().getRefundRequestWindowDays();
        return "Cancelling does not refund your payment by itself. You can request a refund "
                + (days == null ? "" : "within " + days(days) + " ") + "after cancelling; SPACZ decides the amount.";
    }

    private boolean tooLate(Booking booking, Instant when, int noticeHours) {
        Instant start = booking.getStartDate().atStartOfDay(bookingProperties.zone()).toInstant();
        return noticeHours > 0 && when.plus(Duration.ofHours(noticeHours)).isAfter(start);
    }

    private static String duration(int hours) {
        return hours % 24 == 0 ? days(hours / 24) : hours + (hours == 1 ? " hour" : " hours");
    }

    private static String days(int days) {
        return days + (days == 1 ? " day" : " days");
    }
}
