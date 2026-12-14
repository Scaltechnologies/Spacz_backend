package com.spacz.studyhall.transfer;

import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.client.dto.UserSummaryDto;
import com.spacz.studyhall.config.BookingProperties;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.exception.ConflictException;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.exception.SpaczException;
import com.spacz.studyhall.history.ActorType;
import com.spacz.studyhall.history.BookingStatusHistory;
import com.spacz.studyhall.history.BookingStatusHistoryRepository;
import com.spacz.studyhall.incharge.Incharge;
import com.spacz.studyhall.incharge.InchargeGuard;
import com.spacz.studyhall.incharge.InchargeRepository;
import com.spacz.studyhall.incharge.InchargeScope;
import com.spacz.studyhall.repository.BookingRepository;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.service.EnrollmentService;
import com.spacz.studyhall.service.support.PageableSupport;
import com.spacz.studyhall.service.support.VendorAccess;
import com.spacz.studyhall.transfer.TransferViews.BookingTransferHistory;
import com.spacz.studyhall.transfer.TransferViews.BookingTransferInfo;
import com.spacz.studyhall.transfer.TransferViews.OwnershipChange;
import com.spacz.studyhall.transfer.TransferViews.ReceivedFrom;
import com.spacz.studyhall.transfer.TransferViews.RecipientCheck;
import com.spacz.studyhall.transfer.TransferViews.TransferView;
import com.spacz.studyhall.transfer.TransferViews.VendorTransferView;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.Fetch;
import jakarta.persistence.criteria.JoinType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Seat membership transfers: a student hands a confirmed booking to another registered student; the hall
 * (owner, or an incharge whose reach covers the seat) accepts or rejects it.
 *
 * <p>Nothing about the booking changes except its holder: same booking ID and reference, seat, plan, dates,
 * prices, payments and ledger rows. No payment is taken and nothing is refunded.
 *
 * <p>Concurrency: every path that creates or decides a request first row-locks the booking, then the request
 * (always in that order), and re-reads both under the lock. A partial unique index allows at most one PENDING
 * request per booking, and the booking's {@code @Version} catches any write that slipped past the locks.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BookingTransferService {

    private static final Set<String> SORTABLE = Set.of("requestedAt", "reviewedAt", "status");
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "requestedAt").and(Sort.by(Sort.Direction.DESC, "id"));
    private static final char[] REFERENCE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final BookingTransferRepository transferRepository;
    private final BookingRepository bookingRepository;
    private final BookingStatusHistoryRepository historyRepository;
    private final InchargeRepository inchargeRepository;
    private final EnrollmentService enrollmentService;
    private final UserServiceClient userServiceClient;
    private final VendorAccess vendorAccess;
    private final TransferNotifier notifier;
    private final BookingProperties bookingProperties;
    private final Clock clock;

    @PersistenceContext
    private EntityManager entityManager;

    // ── Students ─────────────────────────────────────────────────────────────

    /** Checks a recipient for one of the caller's bookings without creating anything. */
    @Transactional(readOnly = true)
    public RecipientCheck validateRecipient(Long userId, Long bookingId, String spaczIdInput) {
        Booking booking = ownBooking(userId, bookingId);
        requireTransferable(booking);
        requireNoPendingRequest(booking);
        UserSummaryDto recipient = resolveRecipient(spaczIdInput);
        requireRecipientEligible(booking, userId, recipient);
        return new RecipientCheck(recipient.spaczId(), displayName(recipient));
    }

    /** Creates a PENDING request. The booking stays the caller's until the hall accepts. */
    @Transactional
    public TransferView request(Long userId, Long bookingId, String spaczIdInput) {
        Booking booking = ownBooking(userId, bookingId);
        lock(booking);
        if (!booking.getUserId().equals(userId)) {
            throw new ResourceNotFoundException("Booking", bookingId);
        }
        requireTransferable(booking);
        requireNoPendingRequest(booking);
        UserSummaryDto recipient = resolveRecipient(spaczIdInput);
        requireRecipientEligible(booking, userId, recipient);

        UserSummaryDto original = lookup(Set.of(userId)).get(userId);
        BookingTransfer transfer = BookingTransfer.request(newReference(), booking, party(userId, original),
                party(recipient.userId(), recipient), clock.instant());
        try {
            transfer = transferRepository.saveAndFlush(transfer);
        } catch (DataIntegrityViolationException ex) {
            // uq_booking_transfers_one_pending: another request for this booking won the race.
            throw pendingConflict();
        }
        log.info("Transfer {} requested: booking {} from user {} to user {}", transfer.getTransferReference(),
                booking.getBookingReference(), userId, recipient.userId());
        notifier.requested(transfer);
        return TransferView.of(transfer);
    }

    /** Withdraws the caller's PENDING request (409 once the hall has decided). */
    @Transactional
    public TransferView cancel(Long userId, Long transferId) {
        BookingTransfer transfer = transferRepository.findDetailed(transferId)
                .filter(t -> t.getOriginalUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Transfer request", transferId));
        lock(transfer.getBooking());
        lock(transfer);
        transfer.cancel(clock.instant());
        transferRepository.saveAndFlush(transfer);
        log.info("Transfer {} cancelled by user {}", transfer.getTransferReference(), userId);
        notifier.cancelled(transfer);
        return TransferView.of(transfer);
    }

    /** The requests the caller made, newest first (they stay visible after the booking has moved on). */
    @Transactional(readOnly = true)
    public PageResponse<TransferView> myRequests(Long userId, Pageable pageable) {
        return PageResponse.from(transferRepository.findByOriginalUserId(userId,
                PageableSupport.restrictSort(pageable, SORTABLE, DEFAULT_SORT)), TransferView::of);
    }

    /**
     * Transfer state of a booking for its current holder, or for a student who transferred it away (who then sees
     * only their own request). 404 for anyone else, including a recipient before the transfer is approved.
     */
    @Transactional(readOnly = true)
    public BookingTransferInfo bookingInfo(Long userId, Long bookingId) {
        Booking booking = bookingRepository.findDetailed(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
        List<BookingTransfer> mine = transferRepository.findByBookingIdAndOriginalUserIdOrderByRequestedAtDescIdDesc(
                bookingId, userId);
        boolean owner = booking.getUserId().equals(userId);
        if (!owner && mine.isEmpty()) {
            throw new ResourceNotFoundException("Booking", bookingId);
        }
        TransferView latest = mine.isEmpty() ? null : TransferView.of(mine.get(0));
        if (!owner) {
            return new BookingTransferInfo(bookingId, false, false, "This booking now belongs to someone else.",
                    latest, null);
        }
        String reason = ineligibleReason(booking);
        if (reason == null && transferRepository.existsByBookingIdAndStatus(bookingId, TransferStatus.PENDING)) {
            reason = "A transfer request for this booking is already waiting for the hall.";
        }
        ReceivedFrom from = transferRepository
                .findFirstByBookingIdAndRecipientUserIdAndStatusOrderByReviewedAtDescIdDesc(bookingId, userId,
                        TransferStatus.APPROVED)
                .map(t -> new ReceivedFrom(t.getOriginalDisplayName(), t.getReviewedAt()))
                .orElse(null);
        return new BookingTransferInfo(bookingId, true, reason == null, reason, latest, from);
    }

    // ── Halls (owner or incharge) ────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResponse<VendorTransferView> vendorRequests(AuthenticatedUser caller, TransferStatus status,
                                                           Long studyHallId, Pageable pageable) {
        if (studyHallId != null) {
            vendorAccess.ownedHall(caller.userId(), studyHallId);
        } else {
            vendorAccess.vendor(caller.userId());
        }
        Specification<BookingTransfer> spec = Specification.where(fetchBooking())
                .and(eq("vendorId", caller.userId()))
                .and(status == null ? null : eq("status", status))
                .and(studyHallId == null ? null : eq("studyHallId", studyHallId))
                .and(inScope(InchargeGuard.current()));
        return PageResponse.from(transferRepository.findAll(spec,
                PageableSupport.restrictSort(pageable, SORTABLE, DEFAULT_SORT)), VendorTransferView::of);
    }

    @Transactional(readOnly = true)
    public VendorTransferView vendorRequest(AuthenticatedUser caller, Long transferId) {
        return VendorTransferView.of(vendorTransfer(caller, transferId));
    }

    /** A booking's ownership chain and every transfer request on it, for the hall's booking history. */
    @Transactional(readOnly = true)
    public BookingTransferHistory bookingHistory(AuthenticatedUser caller, Long bookingId) {
        Booking booking = bookingRepository.findDetailed(bookingId)
                .filter(b -> b.getStudyHall().isOwnedBy(caller.userId()) && InchargeGuard.allowsBooking(b))
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
        List<BookingTransfer> all = transferRepository.findByBookingIdOrderByRequestedAtAscIdAsc(bookingId);
        List<OwnershipChange> chain = chain(all);
        return new BookingTransferHistory(bookingId, booking.getBookingReference(), !chain.isEmpty(), chain,
                all.stream().map(VendorTransferView::of).toList());
    }

    /**
     * Accepts a request: re-checks everything under the booking lock, hands the booking to the recipient, moves
     * the hall membership, and records who approved it. Any failure rolls the whole change back.
     */
    @Transactional
    public VendorTransferView approve(AuthenticatedUser caller, Long transferId) {
        BookingTransfer transfer = vendorTransfer(caller, transferId);
        vendorAccess.writableHall(caller.userId(), transfer.getStudyHallId());
        Booking booking = transfer.getBooking();
        lock(booking);
        lock(transfer);
        if (!transfer.isPending()) {
            throw new ConflictException("TRANSFER_ALREADY_PROCESSED",
                    "This transfer request was already " + transfer.getStatus().name().toLowerCase(Locale.ROOT));
        }
        if (!booking.getUserId().equals(transfer.getOriginalUserId())) {
            throw new ConflictException("TRANSFER_OWNER_CHANGED",
                    "The booking no longer belongs to the student who asked for this transfer. Reject the request.");
        }
        String notEligible = ineligibleReason(booking);
        if (notEligible != null) {
            throw new ConflictException("TRANSFER_NOT_ELIGIBLE", notEligible + " Reject the request instead.");
        }
        // The recipient must still be a live account with no clashing booking in this hall.
        UserSummaryDto recipient;
        try {
            recipient = userServiceClient.findBySpaczId(transfer.getRecipientSpaczId());
        } catch (SpaczException ex) {
            if (ex.getStatus() == HttpStatus.NOT_FOUND || ex.getStatus() == HttpStatus.UNPROCESSABLE_ENTITY) {
                throw new ConflictException("RECIPIENT_NOT_ELIGIBLE",
                        "The recipient's SPACZ account no longer exists. Reject the request.");
            }
            throw ex;
        }
        if (!recipient.userId().equals(transfer.getRecipientUserId())) {
            throw new ConflictException("RECIPIENT_NOT_ELIGIBLE", "The recipient's SPACZ ID has changed. Reject the request.");
        }
        if (bookingRepository.existsUserOverlap(transfer.getRecipientUserId(), booking.getStudyHall().getId(),
                booking.getStartDate(), booking.getEndDate(), clock.instant())) {
            throw new ConflictException("RECIPIENT_NOT_ELIGIBLE",
                    "The recipient now has their own booking at this hall for some of these dates. Reject the request.");
        }

        Instant now = clock.instant();
        Reviewer reviewer = reviewer(caller);
        Long previousUserId = booking.getUserId();
        booking.transferTo(transfer.getRecipientUserId(), today());
        bookingRepository.saveAndFlush(booking);
        enrollmentService.recordTransferredBooking(booking, previousUserId);
        transfer.approve(now, reviewer.id(), reviewer.role(), reviewer.name());
        transferRepository.saveAndFlush(transfer);
        // The holder changed, the status did not: recorded directly (the status recorder skips same-status rows).
        historyRepository.save(BookingStatusHistory.builder()
                .bookingId(booking.getId())
                .fromStatus(booking.getStatus())
                .toStatus(booking.getStatus())
                .actorType(caller.isAdmin() ? ActorType.ADMIN : ActorType.VENDOR)
                .actorId(reviewer.id())
                .reason(truncate("Membership transferred (" + transfer.getTransferReference() + ") from "
                        + describe(transfer.getOriginalName(), transfer.getOriginalSpaczId()) + " to "
                        + describe(transfer.getRecipientName(), transfer.getRecipientSpaczId()) + "; approved by "
                        + reviewer.name()))
                .createdAt(now)
                .build());
        log.info("Transfer {} approved by {} {}: booking {} now held by user {}", transfer.getTransferReference(),
                reviewer.role(), reviewer.id(), booking.getBookingReference(), transfer.getRecipientUserId());
        notifier.approved(transfer);
        return VendorTransferView.of(transfer);
    }

    /** Declines a request; the booking stays with its holder. The reason (optional) is shown to the student. */
    @Transactional
    public VendorTransferView reject(AuthenticatedUser caller, Long transferId, String reason) {
        BookingTransfer transfer = vendorTransfer(caller, transferId);
        vendorAccess.writableHall(caller.userId(), transfer.getStudyHallId());
        lock(transfer.getBooking());
        lock(transfer);
        Reviewer reviewer = reviewer(caller);
        String clean = reason == null || reason.isBlank() ? null : reason.strip();
        transfer.reject(clock.instant(), reviewer.id(), reviewer.role(), reviewer.name(), clean);
        transferRepository.saveAndFlush(transfer);
        log.info("Transfer {} rejected by {} {}", transfer.getTransferReference(), reviewer.role(), reviewer.id());
        notifier.rejected(transfer);
        return VendorTransferView.of(transfer);
    }

    // ── Shared with other services ───────────────────────────────────────────

    // ── Rules ────────────────────────────────────────────────────────────────

    /** Null when the booking can be transferred, else why not (in words for the student). */
    String ineligibleReason(Booking booking) {
        return switch (booking.getStatus()) {
            case CONFIRMED -> booking.getEndDate().isBefore(today())
                    ? "This booking has already ended." : null;
            case PENDING -> "Only paid (confirmed) bookings can be transferred. Complete the payment first.";
            case CANCELLED -> "A cancelled booking cannot be transferred.";
            case COMPLETED -> "This booking has already ended.";
            case EXPIRED -> "An expired booking cannot be transferred.";
        };
    }

    private void requireTransferable(Booking booking) {
        String reason = ineligibleReason(booking);
        if (reason != null) {
            throw new BusinessRuleException("TRANSFER_NOT_ELIGIBLE", reason);
        }
    }

    private void requireNoPendingRequest(Booking booking) {
        if (transferRepository.existsByBookingIdAndStatus(booking.getId(), TransferStatus.PENDING)) {
            throw pendingConflict();
        }
    }

    private static ConflictException pendingConflict() {
        return new ConflictException("TRANSFER_ALREADY_PENDING",
                "A transfer request for this booking is already waiting for the hall. Cancel it to make a new one.");
    }

    private void requireRecipientEligible(Booking booking, Long holderId, UserSummaryDto recipient) {
        if (recipient.userId().equals(holderId)) {
            throw new BusinessRuleException("CANNOT_TRANSFER_TO_SELF", "That is your own SPACZ ID. Enter the recipient's ID.");
        }
        if (bookingRepository.existsUserOverlap(recipient.userId(), booking.getStudyHall().getId(),
                booking.getStartDate(), booking.getEndDate(), clock.instant())) {
            throw new ConflictException("RECIPIENT_HAS_BOOKING",
                    displayName(recipient) + " already has a booking at this hall for some of these dates.");
        }
    }

    /** Format first (422 INVALID_SPACZ_ID), then user-service (404 RECIPIENT_NOT_FOUND for unknown/deleted). */
    private UserSummaryDto resolveRecipient(String input) {
        String canonical = SpaczIdFormat.normalize(input);
        if (canonical == null) {
            throw new BusinessRuleException("INVALID_SPACZ_ID",
                    "That is not a valid SPACZ ID. It looks like SPZ followed by 7 letters/numbers, e.g. SPZ4K7QX2M.");
        }
        try {
            return userServiceClient.findBySpaczId(canonical);
        } catch (SpaczException ex) {
            if (ex.getStatus() == HttpStatus.NOT_FOUND) {
                throw new SpaczException(HttpStatus.NOT_FOUND, "RECIPIENT_NOT_FOUND",
                        "No SPACZ user has the ID " + canonical + ". Check it with the recipient.");
            }
            throw ex;
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Booking ownBooking(Long userId, Long bookingId) {
        return bookingRepository.findDetailed(bookingId)
                .filter(b -> b.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
    }

    /** The request, if it is at one of the caller's halls and within an incharge's reach; 404 otherwise. */
    private BookingTransfer vendorTransfer(AuthenticatedUser caller, Long transferId) {
        return transferRepository.findDetailed(transferId)
                .filter(t -> t.getVendorId().equals(caller.userId())
                        && t.getBooking().getStudyHall().isOwnedBy(caller.userId()))
                .filter(t -> InchargeGuard.allowsSeat(t.getStudyHallId(), t.getSeatId()))
                .orElseThrow(() -> new ResourceNotFoundException("Transfer request", transferId));
    }

    /** SELECT ... FOR UPDATE and re-read (flush first: refresh discards unflushed changes). */
    private void lock(Object entity) {
        entityManager.flush();
        entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE);
    }

    private record Reviewer(Long id, String role, String name) {
    }

    private Reviewer reviewer(AuthenticatedUser caller) {
        if (caller.isIncharge()) {
            String name = inchargeRepository.findByAccountId(caller.inchargeId()).map(Incharge::getName)
                    .orElse("Incharge");
            return new Reviewer(caller.inchargeId(), "INCHARGE", name + " (incharge)");
        }
        return new Reviewer(caller.userId(), "VENDOR", vendorAccess.vendor(caller.userId()).displayName());
    }

    /** The approved transfers among {@code transfers}, in the order they were approved. */
    public static List<OwnershipChange> chain(List<BookingTransfer> transfers) {
        return transfers.stream().filter(t -> t.getStatus() == TransferStatus.APPROVED)
                .sorted(java.util.Comparator.comparing(BookingTransfer::getReviewedAt)
                        .thenComparing(BookingTransfer::getId))
                .map(OwnershipChange::of).toList();
    }

    private Map<Long, UserSummaryDto> lookup(Set<Long> ids) {
        return userServiceClient.findUsers(ids).stream()
                .collect(Collectors.toMap(UserSummaryDto::userId, u -> u, (a, b) -> a));
    }

    private static BookingTransfer.Party party(Long userId, UserSummaryDto s) {
        if (s == null) {
            return new BookingTransfer.Party(userId, null, null, null);
        }
        String full = s.lastName() == null || s.lastName().isBlank() ? s.firstName() : s.firstName() + " " + s.lastName();
        return new BookingTransfer.Party(userId, truncate(full, 120), truncate(displayName(s), 120), s.spaczId());
    }

    /** First name and last initial ("Priya S."): enough to confirm the person, nothing more. */
    static String displayName(UserSummaryDto s) {
        String first = s.firstName() == null ? "" : s.firstName().strip();
        String last = s.lastName() == null || s.lastName().isBlank() ? "" : " " + s.lastName().strip().charAt(0) + ".";
        String name = (first + last).strip();
        return name.isEmpty() ? "SPACZ user" : name;
    }

    private static String describe(String name, String spaczId) {
        return (name == null ? "a student" : name) + (spaczId == null ? "" : " (" + spaczId + ")");
    }

    private static String truncate(String value) {
        return truncate(value, 500);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(bookingProperties.zone()));
    }

    static String newReference() {
        StringBuilder reference = new StringBuilder("TRF-");
        for (int i = 0; i < 10; i++) {
            reference.append(REFERENCE_ALPHABET[RANDOM.nextInt(REFERENCE_ALPHABET.length)]);
        }
        return reference.toString();
    }

    // ── Specifications ───────────────────────────────────────────────────────

    private static Specification<BookingTransfer> fetchBooking() {
        return (root, query, cb) -> {
            if (query.getResultType() != Long.class && query.getResultType() != long.class) {
                Fetch<Object, Object> booking = root.fetch("booking", JoinType.INNER);
                booking.fetch("studyHall", JoinType.INNER);
                booking.fetch("seat", JoinType.INNER);
            }
            return null;
        };
    }

    private static Specification<BookingTransfer> eq(String field, Object value) {
        return (root, query, cb) -> cb.equal(root.get(field), value);
    }

    /** An incharge sees requests on its whole halls and on seats of its floors. */
    private static Specification<BookingTransfer> inScope(InchargeScope scope) {
        if (scope == null) {
            return null;
        }
        Set<Long> halls = scope.wholeHalls().isEmpty() ? Set.of(-1L) : scope.wholeHalls();
        Set<Long> seats = scope.floorSeatIds().isEmpty() ? Set.of(-1L) : scope.floorSeatIds();
        return (root, query, cb) -> cb.or(root.get("studyHallId").in(halls), root.get("seatId").in(seats));
    }
}
