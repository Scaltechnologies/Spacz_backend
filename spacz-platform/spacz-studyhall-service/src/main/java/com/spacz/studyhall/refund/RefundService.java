package com.spacz.studyhall.refund;

import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.exception.ConflictException;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.payment.entity.Payment;
import com.spacz.studyhall.payment.entity.PaymentAttempt;
import com.spacz.studyhall.payment.entity.PaymentAuditEvent;
import com.spacz.studyhall.payment.enums.PaymentMethod;
import com.spacz.studyhall.payment.enums.PaymentStatus;
import com.spacz.studyhall.payment.gateway.GatewayRefund;
import com.spacz.studyhall.payment.gateway.PaymentGateway;
import com.spacz.studyhall.payment.ledger.TransactionLedger;
import com.spacz.studyhall.payment.repository.PaymentAttemptRepository;
import com.spacz.studyhall.payment.repository.PaymentAuditEventRepository;
import com.spacz.studyhall.payment.repository.PaymentRepository;
import com.spacz.studyhall.repository.BookingRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Refunds, as four separate steps that never imply each other:
 * <ol>
 *   <li><b>Eligibility</b> ({@link #check}): may this booking be refunded at all, and up to how much. The rules an admin can
 *       configure are in {@link CancellationPolicyService}.</li>
 *   <li><b>Request</b>: the student asks. Cancelling a booking does not do this, and neither moves money.</li>
 *   <li><b>Decision</b>: an admin approves an amount or rejects. The amount is always the admin's explicit decision,
 *       never more than what was paid.</li>
 *   <li><b>Execution</b> ({@link #process}): the gateway returns the money; only its confirmation completes a refund.</li>
 * </ol>
 * Every change happens under the payment's row lock (lock order: payment, then refund). The gateway is never called
 * inside a transaction, and always asked "do you have this refund already?" before one is created, so a crash, a lost
 * response or a retry cannot pay out twice.
 */
@Slf4j
@Service
public class RefundService {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Longer than the gateway client's timeouts: nobody else touches the refund while a worker talks to the gateway. */
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration OUTCOME_UNKNOWN_RECHECK = Duration.ofMinutes(5);
    /** The gateway reports the end of a refund by webhook; this is the fallback when that never arrives. */
    private static final Duration IN_PROGRESS_RECHECK = Duration.ofMinutes(30);

    private final RefundRepository refunds;
    private final RefundEventRepository refundEvents;
    private final PaymentRepository payments;
    private final PaymentAttemptRepository attempts;
    private final PaymentAuditEventRepository paymentAudit;
    private final BookingRepository bookings;
    private final PaymentGateway gateway;
    private final TransactionLedger ledger;
    private final RefundNotifier notifier;
    private final Clock clock;
    private final CancellationPolicyService policy;
    private final TransactionTemplate tx;

    /** Off by default: approved refunds then wait as PENDING, and are executed once this is switched on. */
    @Value("${spacz.payment.refund.enabled:false}")
    private boolean gatewayEnabled;

    @PersistenceContext
    private EntityManager entityManager;

    public RefundService(RefundRepository refunds, RefundEventRepository refundEvents, PaymentRepository payments,
                         PaymentAttemptRepository attempts, PaymentAuditEventRepository paymentAudit,
                         BookingRepository bookings, PaymentGateway gateway, TransactionLedger ledger,
                         RefundNotifier notifier, Clock clock, CancellationPolicyService policy,
                         PlatformTransactionManager transactionManager) {
        this.refunds = refunds;
        this.refundEvents = refundEvents;
        this.payments = payments;
        this.attempts = attempts;
        this.paymentAudit = paymentAudit;
        this.bookings = bookings;
        this.gateway = gateway;
        this.ledger = ledger;
        this.notifier = notifier;
        this.clock = clock;
        this.policy = policy;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public boolean isGatewayEnabled() {
        return gatewayEnabled;
    }

    // ── 1. Eligibility ───────────────────────────────────────────────────────

    /**
     * @param code    null when eligible
     * @param payment the payment to refund, when eligible
     * @param latest  the booking's latest refund, if any
     */
    public record Check(String code, String message, BigDecimal maxAmount, Payment payment, Refund latest) {

        public boolean eligible() {
            return code == null;
        }
    }

    /**
     * What no one can override: a cancelled booking, paid online, not refunded yet. The configurable rules come on top,
     * in {@link #checkForStudent} and {@link #initiate}.
     */
    @Transactional(readOnly = true)
    public Check check(Booking booking) {
        List<Refund> existing = refunds.findByBookingIdOrderByIdDesc(booking.getId());
        Refund latest = existing.isEmpty() ? null : existing.get(0);
        Refund active = existing.stream().filter(r -> r.getStatus() != RefundStatus.REJECTED).findFirst().orElse(null);
        if (active != null) {
            return active.getStatus() == RefundStatus.SUCCESSFUL
                    ? no("ALREADY_REFUNDED", "This booking was already refunded.", active)
                    : no("REFUND_IN_PROGRESS", "A refund for this booking is already in progress.", active);
        }
        if (booking.getStatus() != BookingStatus.CANCELLED) {
            return no("BOOKING_NOT_CANCELLED", booking.getStatus() == BookingStatus.CONFIRMED
                    ? "A refund can be requested after the booking is cancelled."
                    : "Only cancelled bookings can be refunded.", latest);
        }
        return checkPayment(booking, latest);
    }

    /** Is there online money of this booking left to return, and how much? */
    private Check checkPayment(Booking booking, Refund latest) {
        List<Payment> paid = payments.findByBookingIdOrderByCreatedAtDescIdDesc(paymentBookingId(booking)).stream()
                .filter(p -> p.getStatus() == PaymentStatus.SUCCESS).toList();
        Payment online = paid.stream().filter(p -> p.getPaymentMethod() == PaymentMethod.ONLINE).findFirst().orElse(null);
        if (online == null) {
            return paid.isEmpty()
                    ? no("NO_PAYMENT", "No successful payment was recorded for this booking, so there is nothing to refund.", latest)
                    : no("PAID_AT_HALL", paidAtHall(booking), latest);
        }
        BigDecimal spokenFor = refunds.findByPaymentIdOrderByIdAsc(online.getId()).stream()
                .filter(r -> r.getStatus() != RefundStatus.REJECTED)
                .map(r -> r.getAmount() != null ? r.getAmount() : r.getMaxAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal max = booking.getTotalPrice().min(online.getFinalAmount().subtract(spokenFor));
        if (max.signum() <= 0) {
            return no("ALREADY_REFUNDED", "The payment of this booking was already refunded.", latest);
        }
        return new Check(null, "You can request a refund. Our team reviews every request and decides the amount.", max,
                online, latest);
    }

    private static String paidAtHall(Booking booking) {
        String phone = booking.getStudyHall().getContactPhone();
        return "This booking was paid at the study hall, so SPACZ cannot refund it. Please contact "
                + booking.getStudyHall().getName() + (phone == null || phone.isBlank() ? "" : " on " + phone.trim())
                + " about a refund.";
    }

    /**
     * {@link #check} plus what applies to a student: it must be their money (after a membership transfer that is still
     * the person who paid, not the new holder), "no" is final for them, and the admin's rules must allow it.
     */
    @Transactional(readOnly = true)
    public Check checkForStudent(Booking booking, Long userId) {
        Check check = check(booking);
        if (check.latest() != null && check.latest().getStatus() == RefundStatus.REJECTED) {
            return no("REQUEST_REJECTED", "Your refund request for this booking was declined.", check.latest());
        }
        if (check.eligible() && !check.payment().getUserId().equals(userId)) {
            return no("NOT_THE_PAYER", "This booking was transferred to you. Only the person who paid for it can request a refund.",
                    check.latest());
        }
        CancellationPolicyService.Refusal refusal = check.eligible()
                ? policy.refundRequestRefusal(booking, cancelledAt(booking)) : null;
        return refusal == null ? check : no(refusal.code(), refusal.message(), check.latest());
    }

    /** The configured rule a cancelled booking misses, or null. An admin can knowingly refund it all the same. */
    @Transactional(readOnly = true)
    public CancellationPolicyService.Refusal ruleMissed(Booking booking) {
        return policy.refundRuleMissed(booking, cancelledAt(booking));
    }

    /** What cancelling this confirmed booking would mean for the student's money. */
    @Transactional(readOnly = true)
    public String outlook(Booking booking, Long userId) {
        Check payment = checkPayment(booking, null);
        if (!payment.eligible()) {
            return payment.message();
        }
        return payment.payment().getUserId().equals(userId) ? policy.refundOutlook(booking)
                : "This booking was transferred to you. Only the person who paid for it can request a refund.";
    }

    /** The booking a student may ask about: one they hold, or one they paid for and transferred away. */
    @Transactional(readOnly = true)
    public Booking bookingOf(Long userId, Long bookingId) {
        return bookings.findDetailed(bookingId)
                .filter(b -> b.getUserId().equals(userId)
                        || payments.existsByBookingIdAndUserIdAndStatus(paymentBookingId(b), userId, PaymentStatus.SUCCESS)
                        || refunds.existsByBookingIdAndUserId(bookingId, userId))
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
    }

    private static Instant cancelledAt(Booking booking) {
        return booking.getCancelledAt() != null ? booking.getCancelledAt() : booking.getUpdatedAt();
    }

    private static Check no(String code, String message, Refund latest) {
        return new Check(code, message, null, null, latest);
    }

    // ── 2. Request ───────────────────────────────────────────────────────────

    @Transactional
    public Refund request(Long userId, Long bookingId, String reason) {
        Booking booking = bookingOf(userId, bookingId);
        Check check = requireEligible(booking, b -> checkForStudent(b, userId));
        Refund refund = open(booking, check, RefundSource.USER_REQUEST, RefundStatus.REQUESTED, reason, userId);
        record(refund, null, "USER", userId, "Requested by the student");
        notifier.requested(refund);
        return refund;
    }

    // ── 3. Decision ──────────────────────────────────────────────────────────

    @Transactional
    public Refund approve(Long refundId, Long adminId, BigDecimal amount, String note) {
        Locked l = lock(refundId);
        requireStatus(l.refund, RefundStatus.REQUESTED, "approved");
        requireAmount(amount, l.refund.getMaxAmount());
        l.refund.setAmount(amount.setScale(2));
        l.refund.setAdminNote(clean(note));
        approveLocked(l.payment, l.refund, adminId, "ADMIN", "Approved: Rs." + amount.setScale(2).toPlainString()
                + (clean(note) != null ? " (" + clean(note) + ")" : ""));
        return l.refund;
    }

    @Transactional
    public Refund reject(Long refundId, Long adminId, String reason) {
        Locked l = lock(refundId);
        requireStatus(l.refund, RefundStatus.REQUESTED, "rejected");
        l.refund.become(RefundStatus.REJECTED);
        l.refund.setRejectionReason(clean(reason));
        l.refund.setRejectedBy(adminId);
        l.refund.setRejectedAt(clock.instant());
        refunds.saveAndFlush(l.refund);
        record(l.refund, RefundStatus.REQUESTED, "ADMIN", adminId, "Rejected: " + clean(reason));
        notifier.rejected(l.refund);
        return l.refund;
    }

    /**
     * An admin starts a refund without a request. The configured rules apply here too, unless the admin says
     * {@code outsideRules}: a deliberate exception, noted in the refund's history.
     */
    @Transactional
    public Refund initiate(Long bookingId, Long adminId, BigDecimal amount, String reason, boolean outsideRules) {
        Booking booking = bookings.findDetailed(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
        Check check = requireEligible(booking, this::check);
        requireAmount(amount, check.maxAmount());
        CancellationPolicyService.Refusal missed = ruleMissed(booking);
        if (missed != null && !outsideRules) {
            throw new BusinessRuleException("REFUND_OUTSIDE_RULES", missed.message());
        }
        Refund refund = open(booking, check, RefundSource.ADMIN, RefundStatus.REQUESTED, reason, adminId);
        record(refund, null, "ADMIN", adminId, "Started by an admin"
                + (missed == null ? "" : ", as an exception to the refund rules (" + missed.code() + ")") + ": " + clean(reason));
        refund.setAmount(amount.setScale(2));
        approveLocked(check.payment(), refund, adminId, "ADMIN", "Approved: Rs." + amount.setScale(2).toPlainString());
        return refund;
    }

    /** Only a FAILED refund can be retried. The gateway is asked for the earlier try first, so it cannot pay twice. */
    @Transactional
    public Refund retry(Long refundId, Long adminId) {
        Locked l = lock(refundId);
        requireStatus(l.refund, RefundStatus.FAILED, "retried");
        l.refund.become(RefundStatus.PENDING);
        l.refund.setNextCheckAt(clock.instant());
        refunds.saveAndFlush(l.refund);
        record(l.refund, RefundStatus.FAILED, "ADMIN", adminId, "Retried (last failure: " + l.refund.getFailureReason() + ")");
        return l.refund;
    }

    /**
     * Money was captured but could not confirm its booking (seat lost, duplicate, amount changed): it is owed back in
     * full without anybody asking. Caller holds the payment row lock and has set the payment to REFUND_PENDING.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Refund openSystemRefund(Payment payment, PaymentAttempt captured, String reason) {
        for (Refund r : refunds.findByPaymentIdOrderByIdAsc(payment.getId())) {
            if (r.getStatus() != RefundStatus.REJECTED) {
                return r;
            }
        }
        Instant now = clock.instant();
        Refund refund = refunds.saveAndFlush(base(payment, RefundSource.SYSTEM, RefundStatus.PENDING, reason, now)
                .bookingId(payment.getBookingId()).bookingReference(payment.getBookingReference())
                .maxAmount(payment.getFinalAmount()).amount(payment.getFinalAmount())
                .gatewayPaymentId(captured == null ? null : captured.getGatewayPaymentId())
                .approvedAt(now).nextCheckAt(now).build());
        record(refund, null, "SYSTEM", null, truncate(reason));
        ledger.recordRefundInitiated(payment, refund, captured);
        return refund;
    }

    // ── 4. Execution ─────────────────────────────────────────────────────────

    /** Approved refunds to hand to the gateway, and ones in progress that are due for a status check. */
    public List<Long> findDueIds() {
        return gatewayEnabled
                ? refunds.findDueIds(List.of(RefundStatus.PENDING, RefundStatus.PROCESSING), clock.instant(), PageRequest.of(0, 100))
                : List.of();
    }

    private record Work(Long refundId, String gatewayPaymentId, String reference, BigDecimal amount,
                        BigDecimal wholeAmount, int attempt, boolean alreadyCreated, String gatewayRefundId) {
    }

    /** Moves one refund forward. Not transactional itself: claim (commit), talk to the gateway, record (commit). */
    @Transactional(propagation = Propagation.NEVER)
    public void process(Long refundId) {
        if (!gatewayEnabled) {
            return;
        }
        Work work = tx.execute(status -> claim(refundId));
        if (work == null) {
            return;
        }
        GatewayRefund result;
        try {
            Optional<GatewayRefund> known = gateway.findRefund(work.gatewayPaymentId(), work.reference(), work.wholeAmount());
            boolean live = known.isPresent() && known.get().getState() != GatewayRefund.State.FAILED;
            // A failed one counts as this try's outcome only if this try created it; an older failure does not block a retry.
            boolean thisTry = work.alreadyCreated() && known.isPresent()
                    && known.get().getGatewayRefundId() != null && known.get().getGatewayRefundId().equals(work.gatewayRefundId());
            if (live || thisTry) {
                result = known.get();
            } else if (work.alreadyCreated()) {
                // The gateway accepted it before but does not list it now: never create another one on a guess.
                throw new IllegalStateException("the gateway does not list refund " + work.gatewayRefundId());
            } else {
                result = gateway.createRefund(work.gatewayPaymentId(), work.wholeAmount() != null ? null : work.amount(),
                        work.reference(), work.reference() + "-" + work.attempt());
            }
        } catch (RuntimeException e) {
            log.warn("Refund {}: outcome unknown, checking again later: {}", work.reference(), e.getMessage());
            tx.executeWithoutResult(status -> postpone(refundId));
            return;
        }
        tx.executeWithoutResult(status -> apply(lock(refundId), result, "GATEWAY"));
    }

    private Work claim(Long refundId) {
        Locked l = lock(refundId);
        Refund r = l.refund;
        Instant now = clock.instant();
        if ((r.getStatus() != RefundStatus.PENDING && r.getStatus() != RefundStatus.PROCESSING)
                || (r.getNextCheckAt() != null && r.getNextCheckAt().isAfter(now))) {
            return null; // finished, or another worker has it
        }
        if (r.getGatewayPaymentId() == null) {
            log.error("Refund {} has no captured gateway payment; needs manual review", r.getRefundReference());
            r.setNextCheckAt(null);
            r.setFailureReason("No captured gateway payment is recorded for this payment; needs manual review");
            refunds.saveAndFlush(r);
            return null;
        }
        if (r.getStatus() == RefundStatus.PENDING) {
            r.become(RefundStatus.PROCESSING);
            r.setProcessingAt(now);
            r.setAttemptCount(r.getAttemptCount() + 1);
            r.setGatewayRefundId(null); // of an earlier, failed try (kept in the history)
            r.setFailureReason(null);
            record(r, RefundStatus.PENDING, "SYSTEM", null, "Sent to the payment gateway (try " + r.getAttemptCount() + ")");
            if (r.getAttemptCount() == 1) {
                notifier.processing(r);
            }
        }
        r.setNextCheckAt(now.plus(LEASE));
        refunds.saveAndFlush(r);
        return new Work(r.getId(), r.getGatewayPaymentId(), r.getRefundReference(), r.getAmount(),
                r.isWholePayment() ? r.getAmount() : null, r.getAttemptCount(), r.getGatewayRefundId() != null,
                r.getGatewayRefundId());
    }

    private void postpone(Long refundId) {
        Refund r = lock(refundId).refund;
        if (r.getStatus() == RefundStatus.PROCESSING) {
            r.setNextCheckAt(clock.instant().plus(OUTCOME_UNKNOWN_RECHECK));
            r.setFailureReason("No clear answer from the payment gateway yet; checking again automatically");
            refunds.saveAndFlush(r);
        }
    }

    /**
     * A refund.* webhook (already authenticated and deduplicated). Returns false when it is not one of our refunds,
     * e.g. one made by hand in the gateway's dashboard.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean onGatewayEvent(GatewayRefund update) {
        Refund refund = refunds.findByGatewayRefundId(update.getGatewayRefundId())
                .or(() -> update.getRefundReference() == null ? Optional.empty()
                        : refunds.findByRefundReference(update.getRefundReference()))
                .orElse(null);
        if (refund == null || !update.getGatewayPaymentId().equals(refund.getGatewayPaymentId())) {
            return false;
        }
        Locked l = lock(refund.getId());
        if (update.getState() != GatewayRefund.State.PROCESSED
                && (l.refund.getStatus() != RefundStatus.PROCESSING || (l.refund.getGatewayRefundId() != null
                && !l.refund.getGatewayRefundId().equals(update.getGatewayRefundId())))) {
            return true; // news about an earlier try, or out of order: the current state is newer
        }
        apply(l, update, "GATEWAY");
        return true;
    }

    /** Records what the gateway says. Only PROCESSED means the money went back; repeating any update changes nothing. */
    private void apply(Locked l, GatewayRefund update, String actor) {
        Refund r = l.refund;
        if (!List.of(RefundStatus.PENDING, RefundStatus.PROCESSING, RefundStatus.FAILED).contains(r.getStatus())) {
            return;
        }
        RefundStatus before = r.getStatus();
        Instant now = clock.instant();
        switch (update.getState()) {
            case PROCESSED -> {
                r.become(RefundStatus.SUCCESSFUL);
                r.setGatewayRefundId(update.getGatewayRefundId());
                r.setFailureReason(null);
                r.setCompletedAt(now);
                r.setNextCheckAt(null);
                refunds.saveAndFlush(r);
                record(r, before, actor, null, "Completed (gateway refund " + update.getGatewayRefundId() + ")");
                completePayment(l.payment, r, now);
                notifier.completed(r);
                log.info("Refund {} completed: payment {} amount {} gateway refund {}", r.getRefundReference(),
                        r.getPaymentId(), r.getAmount(), update.getGatewayRefundId());
            }
            case PENDING -> {
                if (before != RefundStatus.PROCESSING) {
                    return;
                }
                r.setGatewayRefundId(update.getGatewayRefundId());
                r.setNextCheckAt(now.plus(IN_PROGRESS_RECHECK));
                r.setFailureReason(null);
                refunds.saveAndFlush(r);
            }
            case FAILED -> {
                if (before != RefundStatus.PROCESSING) {
                    return;
                }
                r.become(RefundStatus.FAILED);
                if (update.getGatewayRefundId() != null) {
                    r.setGatewayRefundId(update.getGatewayRefundId());
                }
                r.setFailureReason(truncate(update.getFailureReason() != null ? update.getFailureReason()
                        : "The payment gateway could not process the refund"));
                r.setFailedAt(now);
                r.setNextCheckAt(null);
                refunds.saveAndFlush(r);
                record(r, before, actor, null, "Failed: " + r.getFailureReason());
                notifier.failed(r);
            }
        }
    }

    private void completePayment(Payment payment, Refund refund, Instant now) {
        String before = payment.getStatus().name();
        payment.setRefundedAmount(payment.getRefundedAmount().add(refund.getAmount()).min(payment.getFinalAmount()));
        payment.setGatewayRefundId(refund.getGatewayRefundId());
        payment.setRefundedAt(now);
        boolean everything = payment.getRefundedAmount().compareTo(payment.getFinalAmount()) >= 0;
        if (everything) {
            payment.transitionTo(PaymentStatus.REFUNDED);
        }
        payments.saveAndFlush(payment);
        ledger.recordRefundCompleted(payment, refund, capturedAttempt(payment.getId()));
        paymentAudit.save(PaymentAuditEvent.builder().paymentId(payment.getId()).actorType("SYSTEM")
                .action(everything ? "REFUNDED" : "PARTIALLY_REFUNDED").previousStatus(before)
                .newStatus(payment.getStatus().name())
                .metadata("refund=" + refund.getRefundReference() + " amount=" + refund.getAmount()).build());
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private record Locked(Payment payment, Refund refund) {
    }

    /** Locks the refund's payment, then re-reads the refund: every change to a refund queues here. */
    private Locked lock(Long refundId) {
        Refund refund = refunds.findById(refundId).orElseThrow(() -> new ResourceNotFoundException("Refund", refundId));
        Payment payment = lockPayment(refund.getPaymentId());
        entityManager.refresh(refund);
        return new Locked(payment, refund);
    }

    private Payment lockPayment(Long paymentId) {
        Payment payment = payments.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));
        entityManager.flush();
        entityManager.refresh(payment, LockModeType.PESSIMISTIC_WRITE);
        return payment;
    }

    /** Checks, locks the payment, and checks again: two requests at once cannot both pass. */
    private Check requireEligible(Booking booking, java.util.function.Function<Booking, Check> rules) {
        Check check = rules.apply(booking);
        if (check.eligible()) {
            lockPayment(check.payment().getId());
            entityManager.refresh(booking);
            check = rules.apply(booking);
        }
        if (check.eligible()) {
            return check;
        }
        if (check.code().equals("REFUND_IN_PROGRESS") || check.code().equals("ALREADY_REFUNDED")) {
            throw new ConflictException(check.code(), check.message());
        }
        throw new BusinessRuleException("REFUND_NOT_ELIGIBLE", check.message());
    }

    private Refund open(Booking booking, Check check, RefundSource source, RefundStatus status, String reason, Long by) {
        PaymentAttempt captured = capturedAttempt(check.payment().getId());
        return refunds.saveAndFlush(base(check.payment(), source, status, reason, clock.instant())
                .bookingId(booking.getId()).bookingReference(booking.getBookingReference())
                .maxAmount(check.maxAmount())
                .gatewayPaymentId(captured == null ? null : captured.getGatewayPaymentId())
                .requestedBy(by).build());
    }

    private static Refund.RefundBuilder base(Payment payment, RefundSource source, RefundStatus status, String reason, Instant now) {
        return Refund.builder().refundReference(newReference()).paymentId(payment.getId()).userId(payment.getUserId())
                .vendorId(payment.getVendorId()).studyHallId(payment.getStudyHallId()).source(source).status(status)
                .paidAmount(payment.getFinalAmount()).currency(payment.getCurrency()).reason(truncate(clean(reason)))
                .requestedAt(now);
    }

    private void approveLocked(Payment payment, Refund refund, Long adminId, String actor, String note) {
        refund.become(RefundStatus.PENDING);
        refund.setApprovedBy(adminId);
        refund.setApprovedAt(clock.instant());
        refund.setNextCheckAt(clock.instant());
        refunds.saveAndFlush(refund);
        record(refund, RefundStatus.REQUESTED, actor, adminId, note);
        ledger.recordRefundInitiated(payment, refund, capturedAttempt(payment.getId()));
        notifier.approved(refund);
    }

    private void record(Refund refund, RefundStatus from, String actorType, Long actorId, String note) {
        refundEvents.save(RefundEvent.builder().refundId(refund.getId()).fromStatus(from).toStatus(refund.getStatus())
                .actorType(actorType).actorId(actorId).note(truncate(note)).createdAt(clock.instant()).build());
    }

    private static void requireStatus(Refund refund, RefundStatus expected, String action) {
        if (refund.getStatus() != expected) {
            throw new ConflictException("INVALID_REFUND_STATUS", "Only " + expected + " refunds can be " + action
                    + " (this one is " + refund.getStatus() + ")");
        }
    }

    private static void requireAmount(BigDecimal amount, BigDecimal max) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(max) > 0) {
            throw new BusinessRuleException("INVALID_REFUND_AMOUNT",
                    "The refund must be more than Rs.0 and at most Rs." + max.toPlainString());
        }
    }

    /** A multi-seat booking is paid through the group's first booking. */
    private Long paymentBookingId(Booking booking) {
        return booking.isGrouped()
                ? bookings.findByGroupReferenceOrderByIdAsc(booking.getGroupReference()).get(0).getId() : booking.getId();
    }

    private PaymentAttempt capturedAttempt(Long paymentId) {
        return attempts.findByPaymentIdOrderByAttemptNumberDesc(paymentId).stream()
                .filter(a -> a.getStatus() == PaymentStatus.SUCCESS && a.getGatewayPaymentId() != null)
                .findFirst().orElse(null);
    }

    /** "RFD-" + 12 characters. */
    static String newReference() {
        StringBuilder reference = new StringBuilder("RFD-");
        for (int i = 0; i < 12; i++) {
            reference.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return reference.toString();
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }
}
