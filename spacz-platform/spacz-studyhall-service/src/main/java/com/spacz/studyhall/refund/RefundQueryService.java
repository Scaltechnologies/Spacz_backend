package com.spacz.studyhall.refund;

import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.client.dto.UserSummaryDto;
import com.spacz.studyhall.config.BookingProperties;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.exception.SpaczException;
import com.spacz.studyhall.payment.entity.Payment;
import com.spacz.studyhall.payment.repository.PaymentRepository;
import com.spacz.studyhall.refund.RefundViews.AdminRefund;
import com.spacz.studyhall.refund.RefundViews.AuditStep;
import com.spacz.studyhall.refund.RefundViews.Cancellation;
import com.spacz.studyhall.refund.RefundViews.Eligibility;
import com.spacz.studyhall.refund.RefundViews.RefundView;
import com.spacz.studyhall.refund.RefundViews.StatusTotal;
import com.spacz.studyhall.refund.RefundViews.Step;
import com.spacz.studyhall.refund.RefundViews.Summary;
import com.spacz.studyhall.repository.BookingRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Read side of refunds. Students see their own, partners those at their halls, admins everything. */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RefundQueryService {

    private final RefundService refundService;
    private final RefundRepository refunds;
    private final RefundEventRepository events;
    private final BookingRepository bookings;
    private final PaymentRepository payments;
    private final UserServiceClient users;
    private final BookingProperties bookingProperties;
    private final CancellationPolicyService policy;
    private final Clock clock;

    // ── Students ─────────────────────────────────────────────────────────────

    public Eligibility eligibility(Long userId, Long bookingId) {
        Booking booking = refundService.bookingOf(userId, bookingId);
        RefundService.Check check = refundService.checkForStudent(booking, userId);
        // A refund that belongs to a previous holder of this booking is not this student's business.
        Refund own = check.latest() != null && check.latest().getUserId().equals(userId) ? check.latest() : null;
        return new Eligibility(bookingId, check.eligible(), check.code(), check.message(), check.maxAmount(), "INR",
                own == null ? null : view(own, booking, null, true), false, cancellation(booking, userId));
    }

    private Cancellation cancellation(Booking booking, Long userId) {
        if (booking.getStatus() != BookingStatus.CONFIRMED || !booking.getUserId().equals(userId)
                || !booking.getStartDate().isAfter(LocalDate.now(clock.withZone(bookingProperties.zone())))) {
            return null;
        }
        CancellationPolicyService.Refusal refusal = policy.cancellationRefusal(booking);
        return new Cancellation(refusal == null, refusal == null ? null : refusal.code(),
                refusal == null ? null : refusal.message(), refundService.outlook(booking, userId));
    }

    public PageResponse<RefundView> mine(Long userId, Pageable pageable) {
        return page(refunds.findByUserIdOrderByRequestedAtDescIdDesc(userId, unsorted(pageable)), false);
    }

    public RefundView mine(Long userId, Long refundId) {
        Refund refund = refunds.findById(refundId).filter(r -> r.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Refund", refundId));
        return view(refund, booking(refund), null, true);
    }

    // ── Partners ─────────────────────────────────────────────────────────────

    public PageResponse<RefundView> forVendor(Long vendorId, Long studyHallId, RefundStatus status, Long bookingId,
                                              Pageable pageable) {
        return page(refunds.findForVendor(vendorId, studyHallId, status, bookingId, unsorted(pageable)), true);
    }

    public RefundView forVendor(Long vendorId, Long refundId) {
        Refund refund = refunds.findById(refundId).filter(r -> r.getVendorId().equals(vendorId))
                .orElseThrow(() -> new ResourceNotFoundException("Refund", refundId));
        return view(refund, booking(refund), name(students(Set.of(refund.getUserId())).get(refund.getUserId())), true);
    }

    // ── Admins ───────────────────────────────────────────────────────────────

    public record Filter(String q, RefundStatus status, RefundSource source, Long studyHallId, Long vendorId, Long userId,
                         Long bookingId, LocalDate from, LocalDate to) {
    }

    public PageResponse<AdminRefund> search(Filter f, Pageable pageable) {
        Page<Refund> page = refunds.findAll((root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (f.q() != null && !f.q().isBlank()) {
                String like = "%" + f.q().trim().toUpperCase(Locale.ENGLISH).replace("%", "").replace("_", "") + "%";
                p.add(cb.or(cb.like(root.get("refundReference"), like), cb.like(root.get("bookingReference"), like),
                        cb.like(cb.upper(root.get("gatewayPaymentId")), like), cb.like(cb.upper(root.get("gatewayRefundId")), like)));
            }
            Map<String, Object> equal = new java.util.LinkedHashMap<>();
            equal.put("status", f.status());
            equal.put("source", f.source());
            equal.put("studyHallId", f.studyHallId());
            equal.put("vendorId", f.vendorId());
            equal.put("userId", f.userId());
            equal.put("bookingId", f.bookingId());
            equal.forEach((field, value) -> {
                if (value != null) {
                    p.add(cb.equal(root.get(field), value));
                }
            });
            if (f.from() != null) {
                p.add(cb.greaterThanOrEqualTo(root.get("requestedAt"), f.from().atStartOfDay(bookingProperties.zone()).toInstant()));
            }
            if (f.to() != null) {
                p.add(cb.lessThan(root.get("requestedAt"), f.to().plusDays(1).atStartOfDay(bookingProperties.zone()).toInstant()));
            }
            return cb.and(p.toArray(Predicate[]::new));
        }, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, "requestedAt").and(Sort.by(Sort.Direction.DESC, "id"))));
        Map<Long, Booking> byId = bookings(page);
        Map<Long, Payment> paid = payments.findAllById(page.map(Refund::getPaymentId).toSet()).stream()
                .collect(Collectors.toMap(Payment::getId, Function.identity()));
        Map<Long, UserSummaryDto> students = students(page.map(Refund::getUserId).toSet());
        return PageResponse.from(page, r -> adminView(r, byId.get(r.getBookingId()), paid.get(r.getPaymentId()),
                students.get(r.getUserId()), List.of()));
    }

    public AdminRefund get(Long refundId) {
        Refund r = refunds.findById(refundId).orElseThrow(() -> new ResourceNotFoundException("Refund", refundId));
        List<AuditStep> history = events.findByRefundIdOrderByCreatedAtAscIdAsc(refundId).stream()
                .map(e -> new AuditStep(e.getFromStatus(), e.getToStatus(), e.getActorType(), e.getActorId(), e.getNote(),
                        e.getCreatedAt())).toList();
        return adminView(r, booking(r), payments.findById(r.getPaymentId()).orElseThrow(),
                students(Set.of(r.getUserId())).get(r.getUserId()), history);
    }

    /** Can an admin start a refund for this booking (without a request)? */
    public Eligibility adminEligibility(Long bookingId) {
        Booking booking = booking(bookingId);
        RefundService.Check check = refundService.check(booking);
        CancellationPolicyService.Refusal missed = check.eligible() ? refundService.ruleMissed(booking) : null;
        return new Eligibility(bookingId, check.eligible(), check.code(),
                missed != null ? missed.message()
                        : check.eligible() ? "Paid online and cancelled: can be refunded." : check.message(),
                check.maxAmount(), "INR",
                check.latest() == null ? null : view(check.latest(), booking, null, false), missed != null, null);
    }

    public Summary summary() {
        Map<RefundStatus, StatusTotal> byStatus = new EnumMap<>(RefundStatus.class);
        for (RefundStatus status : RefundStatus.values()) {
            byStatus.put(status, new StatusTotal(0, BigDecimal.ZERO));
        }
        refunds.totals().forEach(t -> byStatus.put(t.getStatus(), new StatusTotal(t.getRefunds(), t.getAmount())));
        return new Summary(byStatus, refundService.isGatewayEnabled());
    }

    // ── Mapping ──────────────────────────────────────────────────────────────

    private PageResponse<RefundView> page(Page<Refund> page, boolean withStudent) {
        Map<Long, Booking> byId = bookings(page);
        Map<Long, UserSummaryDto> students = withStudent ? students(page.map(Refund::getUserId).toSet()) : Map.of();
        return PageResponse.from(page, r -> view(r, byId.get(r.getBookingId()), name(students.get(r.getUserId())), false));
    }

    private RefundView view(Refund r, Booking b, String studentName, boolean withHistory) {
        return new RefundView(r.getId(), r.getRefundReference(), r.getStatus(), statusMessage(r), r.getSource(),
                r.getBookingId(), r.getBookingReference(), b.getStatus(), r.getStudyHallId(), b.getStudyHall().getName(),
                b.getSeat().getSeatNumber(), b.getStartDate(), b.getEndDate(), r.getPaidAmount(), r.getAmount(),
                r.getCurrency(), r.getReason(), r.getRejectionReason(), b.getCancellationReason(), b.getCancelledAt(),
                r.getGatewayRefundId(), studentName, r.getRequestedAt(), r.getApprovedAt(), r.getProcessingAt(),
                r.getCompletedAt(), r.getRejectedAt(), r.getFailedAt(),
                withHistory ? events.findByRefundIdOrderByCreatedAtAscIdAsc(r.getId()).stream()
                        .map(e -> new Step(e.getToStatus(), e.getCreatedAt())).toList() : List.of());
    }

    static String statusMessage(Refund r) {
        return switch (r.getStatus()) {
            case REQUESTED -> "Waiting for the SPACZ team to review the request.";
            case PENDING -> "Approved. The refund will be sent to the payment provider.";
            case PROCESSING -> "Being processed by the payment provider.";
            case SUCCESSFUL -> "Refunded to the original payment method. The bank may take a few days to show it.";
            case FAILED -> "The payment provider could not complete the refund yet. The SPACZ team is following up.";
            case REJECTED -> "The request was declined.";
        };
    }

    private AdminRefund adminView(Refund r, Booking b, Payment p, UserSummaryDto s, List<AuditStep> history) {
        return new AdminRefund(r.getId(), r.getRefundReference(), r.getStatus(), r.getSource(), r.getBookingId(),
                r.getBookingReference(), b.getStatus(), r.getStudyHallId(), b.getStudyHall().getName(),
                b.getSeat().getSeatNumber(), b.getStartDate(), b.getEndDate(), b.getTotalPrice(), b.getDiscountAmount(),
                b.getCouponCode(), b.getCouponDiscount(), b.getCreatedAt(), b.getCancelledAt(), b.getCancellationReason(),
                r.getUserId(), name(s), s == null ? null : s.phone(), s == null ? null : s.email(), r.getVendorId(),
                b.getStudyHall().getVendor().displayName(), r.getPaymentId(), p.getStatus(), p.getPaymentMethod(),
                r.getGatewayPaymentId(), r.getGatewayRefundId(), r.getPaidAmount(), r.getMaxAmount(), r.getAmount(),
                r.getCurrency(), r.getReason(), r.getAdminNote(), r.getRejectionReason(), r.getFailureReason(),
                r.getAttemptCount(), r.getRequestedBy(), r.getApprovedBy(), r.getRejectedBy(), r.getRequestedAt(),
                r.getApprovedAt(), r.getProcessingAt(), r.getCompletedAt(), r.getRejectedAt(), r.getFailedAt(),
                refundService.isGatewayEnabled(), history);
    }

    private Booking booking(Refund refund) {
        return booking(refund.getBookingId());
    }

    private Booking booking(Long id) {
        return bookings.findDetailed(id).orElseThrow(() -> new ResourceNotFoundException("Booking", id));
    }

    private Map<Long, Booking> bookings(Page<Refund> page) {
        return bookings.findAllById(page.map(Refund::getBookingId).toSet()).stream()
                .collect(Collectors.toMap(Booking::getId, Function.identity()));
    }

    private Map<Long, UserSummaryDto> students(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        try {
            return users.findUsers(ids).stream().collect(Collectors.toMap(UserSummaryDto::userId, Function.identity(), (a, b) -> a));
        } catch (SpaczException ex) {
            log.warn("Student details unavailable: {}", ex.getMessage());
            return Map.of();
        }
    }

    private static String name(UserSummaryDto s) {
        return s == null ? null : s.firstName() + (s.lastName() == null ? "" : " " + s.lastName());
    }

    private static Pageable unsorted(Pageable p) {
        return PageRequest.of(p.getPageNumber(), p.getPageSize());
    }
}
