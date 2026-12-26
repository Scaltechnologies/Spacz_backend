package com.spacz.studyhall.service.impl;

import com.spacz.studyhall.incharge.InchargeGuard;
import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.client.dto.UserSummaryDto;
import com.spacz.studyhall.config.BookingProperties;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.dto.booking.BookingQuoteResponse;
import com.spacz.studyhall.dto.booking.BookingResponse;
import com.spacz.studyhall.dto.booking.CreateBookingRequest;
import com.spacz.studyhall.dto.booking.CreateGroupBookingRequest;
import com.spacz.studyhall.dto.booking.GroupQuoteResponse;
import com.spacz.studyhall.dto.booking.VendorBookingResponse;
import com.spacz.studyhall.dto.enrollment.StudentInfo;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.coupon.CouponService;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.entity.HoldType;
import com.spacz.studyhall.entity.Program;
import com.spacz.studyhall.entity.Seat;
import com.spacz.studyhall.entity.SeatStatus;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.exception.ConflictException;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.exception.SpaczException;
import com.spacz.studyhall.history.ActorType;
import com.spacz.studyhall.history.BookingStatusChangedEvent;
import com.spacz.studyhall.mapper.BookingMapper;
import com.spacz.studyhall.payment.enums.PaymentStatus;
import com.spacz.studyhall.payment.repository.PaymentRepository;
import com.spacz.studyhall.refund.CancellationPolicyService;
import com.spacz.studyhall.repository.BookingRepository;
import com.spacz.studyhall.repository.BookingSpecifications;
import com.spacz.studyhall.repository.ProgramRepository;
import com.spacz.studyhall.repository.SeatRepository;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.service.BookingService;
import com.spacz.studyhall.service.EnrollmentService;
import com.spacz.studyhall.service.support.PageableSupport;
import com.spacz.studyhall.service.support.PriceBreakdown;
import com.spacz.studyhall.transfer.BookingTransfer;
import com.spacz.studyhall.transfer.BookingTransferRepository;
import com.spacz.studyhall.transfer.BookingTransferService;
import com.spacz.studyhall.transfer.TransferStatus;
import com.spacz.studyhall.transfer.TransferViews.OwnershipChange;
import com.spacz.studyhall.service.support.VendorAccess;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class BookingServiceImpl implements BookingService {

    private static final Set<String> SORTABLE = Set.of("createdAt", "startDate", "endDate", "status", "totalPrice");
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");
    private static final char[] REFERENCE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final BookingRepository bookingRepository;
    private final SeatRepository seatRepository;
    private final ProgramRepository programRepository;
    private final VendorAccess vendorAccess;
    private final EnrollmentService enrollmentService;
    private final UserServiceClient userServiceClient;
    private final BookingMapper mapper;
    private final BookingProperties properties;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final BookingPricing pricing;
    private final BookingTransferRepository transferRepository;
    private final CouponService coupons;
    private final CancellationPolicyService cancellationPolicy;

    private final PaymentRepository paymentRepository;

    /** Field-injected (not a constructor argument) so unit tests can build the service positionally. */
    @PersistenceContext
    private EntityManager entityManager;

    /**
     * Double-booking prevention, in order:
     * <ol>
     *   <li>{@code SELECT ... FOR UPDATE} on the seat: concurrent requests for this seat queue here</li>
     *   <li>stale PENDING holds on the seat are expired</li>
     *   <li>overlap check against PENDING/CONFIRMED bookings</li>
     *   <li>PostgreSQL exclusion constraint on (seat_id, daterange) as the last line of defence</li>
     * </ol>
     * The price is always computed here (seat → block → hall, then {@link BookingPricing}), never taken from the client.
     */
    @Override
    @Transactional
    public BookingResponse create(Long userId, CreateBookingRequest request) {
        Instant now = clock.instant();
        LocalDate today = today();
        BookingPlan plan = request.effectivePlan();
        LocalDate start = request.startDate();
        LocalDate end = request.effectiveEndDate();
        validateDates(plan, start, end, today);

        Seat seat = seatRepository.findByIdForUpdate(request.seatId())
                .orElseThrow(() -> new ResourceNotFoundException("Seat", request.seatId()));
        StudyHall hall = seat.getStudyHall();
        BigDecimal unitPrice = bookableUnitPrice(seat, request.studyHallId(), plan);
        Program program = null;
        if (request.programId() != null) {
            program = programRepository.findById(request.programId()).filter(Program::isActive)
                    .orElseThrow(() -> new ResourceNotFoundException("Program", request.programId()));
        }

        expireStaleHolds(seat.getId(), now);
        checkAvailability(userId, seat, start, end, now);

        Booking booking = Booking.hold(newReference(), userId, seat, program, plan, start, end, unitPrice,
                now.plus(properties.holdDuration()));
        PriceBreakdown price = pricing.price(userId, hall.getId(), hall.getVendor().getVendorId(), plan, start, end, unitPrice, now);
        CouponService.Applied coupon = request.hasCoupon()
                ? coupons.lockAndApply(request.couponCode(), new CouponService.Basket(userId, hall.getId(), plan, List.of(price)), now)
                : null;
        booking.applyPricing(coupon == null ? price : coupon.prices().get(0));
        if (properties.autoConfirm()) {
            // Dev/demo only: bypasses payment entirely. BOOKING_AUTO_CONFIRM must be false wherever payments are used.
            booking.confirm(now);
        }
        try {
            booking = bookingRepository.saveAndFlush(booking);
        } catch (DataIntegrityViolationException ex) {
            // Exclusion constraint: another transaction booked this seat for overlapping dates.
            throw new ConflictException("SEAT_UNAVAILABLE",
                    "Seat " + seat.getSeatNumber() + " is already booked for some of the selected dates");
        }
        if (coupon != null) {
            coupons.reserve(coupon, booking, now);
        }
        log.info("Booking {} created: user {} seat {} {} {}..{} ({})", booking.getBookingReference(), userId,
                seat.getId(), plan, start, end, booking.getStatus());
        recordStatus(booking, null, ActorType.USER, userId, null,
                booking.getStatus() == BookingStatus.CONFIRMED ? "Booked (auto-confirmed, no payment)" : "Booked; seat held");
        publish(booking, "BOOKING_CREATED", "Booked seat " + seat.getSeatNumber() + " at " + hall.getName()
                + " from " + start + " to " + end);
        if (booking.getStatus() == BookingStatus.CONFIRMED) {
            enrollmentService.recordConfirmedBooking(booking);
            publish(booking, "BOOKING_CONFIRMED", "Booking " + booking.getBookingReference() + " confirmed");
        }
        return mapper.toResponse(booking);
    }

    /**
     * Multi-seat booking. Same protections as {@link #create} for every seat: seats are locked in ID order (so two
     * group bookings can't deadlock), stale holds released, overlaps checked, and the exclusion constraint is the
     * backstop. Any failure rolls back every seat. The student's own overlap rule (one booking per hall for the
     * same dates) is checked once for the whole group; the group's own seats don't count against it.
     */
    @Override
    @Transactional
    public BookingResponse createGroup(Long userId, CreateGroupBookingRequest request) {
        Instant now = clock.instant();
        BookingPlan plan = request.forSeat(null).effectivePlan();
        LocalDate start = request.startDate();
        LocalDate end = request.forSeat(null).effectiveEndDate();
        validateDates(plan, start, end, today());

        List<Seat> seats = lockSeats(request.seatIds());
        Program program = null;
        if (request.programId() != null) {
            program = programRepository.findById(request.programId()).filter(Program::isActive)
                    .orElseThrow(() -> new ResourceNotFoundException("Program", request.programId()));
        }
        StudyHall hall = seats.get(0).getStudyHall();
        List<BigDecimal> unitPrices = new ArrayList<>();
        for (Seat seat : seats) {
            unitPrices.add(bookableUnitPrice(seat, request.studyHallId(), plan));
            expireStaleHolds(seat.getId(), now);
        }
        checkGroupAvailability(userId, hall, seats, start, end, now);

        String groupReference = newGroupReference();
        Instant holdUntil = now.plus(properties.holdDuration());
        List<PriceBreakdown> prices = new ArrayList<>();
        for (int i = 0; i < seats.size(); i++) {
            prices.add(pricing.price(userId, hall.getId(), hall.getVendor().getVendorId(), plan, start, end,
                    unitPrices.get(i), now, i == 0));
        }
        CouponService.Applied coupon = request.forSeat(null).hasCoupon()
                ? coupons.lockAndApply(request.couponCode(), new CouponService.Basket(userId, hall.getId(), plan, prices), now)
                : null;
        List<Booking> created = new ArrayList<>();
        for (int i = 0; i < seats.size(); i++) {
            Seat seat = seats.get(i);
            Booking booking = Booking.hold(newReference(), userId, seat, program, plan, start, end, unitPrices.get(i),
                    holdUntil);
            booking.joinGroup(groupReference);
            booking.applyPricing((coupon == null ? prices : coupon.prices()).get(i));
            if (properties.autoConfirm()) {
                booking.confirm(now); // dev/demo only, as for single bookings
            }
            try {
                created.add(bookingRepository.saveAndFlush(booking));
            } catch (DataIntegrityViolationException ex) {
                throw new ConflictException("SEAT_UNAVAILABLE",
                        "Seat " + seat.getSeatNumber() + " is already booked for some of the selected dates");
            }
        }
        if (coupon != null) {
            coupons.reserve(coupon, created.get(0), now); // one use for the whole group
        }
        String seatList = seats.stream().map(Seat::getSeatNumber).collect(Collectors.joining(", "));
        log.info("Group booking {} created: user {} seats {} {} {}..{}", groupReference, userId, seatList, plan, start, end);
        for (Booking booking : created) {
            recordStatus(booking, null, ActorType.USER, userId, null, booking.getStatus() == BookingStatus.CONFIRMED
                    ? "Booked with " + (seats.size() - 1) + " other seat(s) (auto-confirmed, no payment)"
                    : "Booked with " + (seats.size() - 1) + " other seat(s) (" + groupReference + "); seat held");
            if (booking.getStatus() == BookingStatus.CONFIRMED) {
                enrollmentService.recordConfirmedBooking(booking);
            }
        }
        Booking primary = created.get(0);
        publish(primary, "BOOKING_CREATED", "Booked " + seats.size() + " seats (" + seatList + ") at " + hall.getName()
                + " from " + start + " to " + end);
        return mapper.toResponse(primary).withGroup(mapper.toGroupSummary(created));
    }

    @Override
    @Transactional(readOnly = true)
    public GroupQuoteResponse quoteGroup(Long userId, CreateGroupBookingRequest request) {
        Instant now = clock.instant();
        BookingPlan plan = request.forSeat(null).effectivePlan();
        LocalDate start = request.startDate();
        LocalDate end = request.forSeat(null).effectiveEndDate();
        validateDates(plan, start, end, today());

        List<Seat> seats = new ArrayList<>();
        for (Long seatId : request.seatIds().stream().sorted().toList()) {
            seats.add(seatRepository.findById(seatId).orElseThrow(() -> new ResourceNotFoundException("Seat", seatId)));
        }
        StudyHall hall = seats.get(0).getStudyHall();
        List<BookingQuoteResponse> quotes = new ArrayList<>();
        List<BigDecimal> unitPrices = new ArrayList<>();
        for (Seat seat : seats) {
            unitPrices.add(bookableUnitPrice(seat, request.studyHallId(), plan));
        }
        checkGroupAvailability(userId, hall, seats, start, end, now);
        List<PriceBreakdown> prices = new ArrayList<>();
        for (int i = 0; i < seats.size(); i++) {
            prices.add(pricing.price(userId, hall.getId(), hall.getVendor().getVendorId(), plan, start, end,
                    unitPrices.get(i), now, i == 0));
        }
        CouponService.Applied coupon = request.forSeat(null).hasCoupon()
                ? coupons.preview(request.couponCode(), new CouponService.Basket(userId, hall.getId(), plan, prices), now)
                : null;
        BigDecimal base = BigDecimal.ZERO, discount = BigDecimal.ZERO, fees = BigDecimal.ZERO, taxes = BigDecimal.ZERO,
                total = BigDecimal.ZERO;
        long units = 0;
        for (int i = 0; i < seats.size(); i++) {
            Seat seat = seats.get(i);
            PriceBreakdown price = (coupon == null ? prices : coupon.prices()).get(i);
            quotes.add(new BookingQuoteResponse(hall.getId(), hall.getName(), seat.getId(), seat.getSeatNumber(), plan,
                    start, end, price.units(), price.unitPrice(), price.baseAmount(), price.discountAmount(),
                    price.offerId(), price.offerTitle(), price.platformCharges(), price.taxes(), price.total(),
                    price.couponCode(), price.couponDiscount(), price.replacedOfferTitle()));
            units = price.units();
            base = base.add(price.baseAmount());
            discount = discount.add(price.discountAmount());
            fees = fees.add(price.platformCharges());
            taxes = taxes.add(price.taxes());
            total = total.add(price.total());
        }
        return new GroupQuoteResponse(hall.getId(), hall.getName(), plan, start, end, units, quotes, base, discount,
                fees, taxes, total, coupon == null ? null : coupon.coupon().getCode(),
                coupon == null ? BigDecimal.ZERO : coupon.discount());
    }

    @Override
    @Transactional(readOnly = true)
    public Long paymentBookingId(Long bookingId) {
        return bookingRepository.findById(bookingId)
                .filter(Booking::isGrouped)
                .map(b -> bookingRepository.findByGroupReferenceOrderByIdAsc(b.getGroupReference()).get(0).getId())
                .orElse(bookingId);
    }

    /** Row-locks the seats in ascending ID order: concurrent requests for overlapping seat sets queue, never deadlock. */
    private List<Seat> lockSeats(List<Long> seatIds) {
        List<Seat> seats = new ArrayList<>();
        for (Long seatId : seatIds.stream().sorted().toList()) {
            seats.add(seatRepository.findByIdForUpdate(seatId)
                    .orElseThrow(() -> new ResourceNotFoundException("Seat", seatId)));
        }
        return seats;
    }

    private void checkGroupAvailability(Long userId, StudyHall hall, List<Seat> seats, LocalDate start, LocalDate end,
                                        Instant now) {
        List<String> taken = seats.stream()
                .filter(seat -> bookingRepository.existsOverlapping(seat.getId(), start, end, BookingStatus.OCCUPYING))
                .map(Seat::getSeatNumber).toList();
        if (!taken.isEmpty()) {
            throw new ConflictException("SEAT_UNAVAILABLE", (taken.size() == 1 ? "Seat " : "Seats ")
                    + String.join(", ", taken) + (taken.size() == 1 ? " is" : " are")
                    + " already booked for some of the selected dates");
        }
        if (bookingRepository.existsUserOverlap(userId, hall.getId(), start, end, now)) {
            throw new ConflictException("DUPLICATE_BOOKING",
                    "You already have a booking in this study hall for some of these dates");
        }
    }

    /** Same validation and pricing as {@link #create}, without holding the seat. */
    @Override
    @Transactional(readOnly = true)
    public BookingQuoteResponse quote(Long userId, CreateBookingRequest request) {
        Instant now = clock.instant();
        BookingPlan plan = request.effectivePlan();
        LocalDate start = request.startDate();
        LocalDate end = request.effectiveEndDate();
        validateDates(plan, start, end, today());

        Seat seat = seatRepository.findById(request.seatId())
                .orElseThrow(() -> new ResourceNotFoundException("Seat", request.seatId()));
        StudyHall hall = seat.getStudyHall();
        BigDecimal unitPrice = bookableUnitPrice(seat, request.studyHallId(), plan);
        checkAvailability(userId, seat, start, end, now);

        PriceBreakdown price = pricing.price(userId, hall.getId(), hall.getVendor().getVendorId(), plan, start, end, unitPrice, now);
        if (request.hasCoupon()) {
            price = coupons.preview(request.couponCode(),
                    new CouponService.Basket(userId, hall.getId(), plan, List.of(price)), now).prices().get(0);
        }
        return new BookingQuoteResponse(hall.getId(), hall.getName(), seat.getId(), seat.getSeatNumber(), plan, start,
                end, price.units(), price.unitPrice(), price.baseAmount(), price.discountAmount(), price.offerId(),
                price.offerTitle(), price.platformCharges(), price.taxes(), price.total(), price.couponCode(),
                price.couponDiscount(), price.replacedOfferTitle());
    }

    /** The seat must belong to the hall, the hall and seat must be bookable online, and the plan offered. */
    private BigDecimal bookableUnitPrice(Seat seat, Long studyHallId, BookingPlan plan) {
        StudyHall hall = seat.getStudyHall();
        if (!hall.getId().equals(studyHallId)) {
            throw new ResourceNotFoundException("Seat " + seat.getId() + " not found in study hall " + studyHallId);
        }
        if (!hall.isBookable()) {
            throw new BusinessRuleException("STUDY_HALL_NOT_BOOKABLE", "This study hall is not accepting bookings");
        }
        if (seat.getStatus() != SeatStatus.AVAILABLE) {
            throw new BusinessRuleException("SEAT_NOT_BOOKABLE", "Seat " + seat.getSeatNumber() + " is not available online");
        }
        BigDecimal unitPrice = seat.effectivePrice(plan);
        if (unitPrice == null) {
            throw new BusinessRuleException("PLAN_NOT_OFFERED",
                    plan + " bookings are not offered for seat " + seat.getSeatNumber());
        }
        return unitPrice;
    }

    private void checkAvailability(Long userId, Seat seat, LocalDate start, LocalDate end, Instant now) {
        if (bookingRepository.existsOverlapping(seat.getId(), start, end, BookingStatus.OCCUPYING)) {
            throw new ConflictException("SEAT_UNAVAILABLE",
                    "Seat " + seat.getSeatNumber() + " is already booked for some of the selected dates");
        }
        if (bookingRepository.existsUserOverlap(userId, seat.getStudyHall().getId(), start, end, now)) {
            throw new ConflictException("DUPLICATE_BOOKING",
                    "You already have a booking in this study hall for some of these dates");
        }
    }

    @Override
    @Transactional
    public BookingResponse confirmByAdmin(Long adminId, Long bookingId, String reason) {
        Booking booking = bookingRepository.findDetailed(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
        BookingStatus previous = booking.getStatus();
        booking.confirm(clock.instant());
        bookingRepository.saveAndFlush(booking);
        String note = reason == null || reason.isBlank() ? "" : ": " + reason.strip();
        recordStatus(booking, previous, ActorType.ADMIN, adminId, null,
                "Confirmed manually by an admin (no in-app payment)" + note);
        enrollmentService.recordConfirmedBooking(booking);
        log.info("Booking {} confirmed manually by an admin (no in-app payment)", booking.getBookingReference());
        publish(booking, "BOOKING_CONFIRMED", "Booking " + booking.getBookingReference() + " confirmed");
        return mapper.toResponse(booking);
    }

    /**
     * Never catches DataIntegrityViolationException: after a failed flush the session is unusable. The
     * seat is checked first, under the same seat row lock booking creation takes, so the exclusion
     * constraint cannot fire here.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public PaidConfirmation confirmAfterPayment(Long bookingId, Long paymentId, BigDecimal paidAmount,
                                                ActorType actorType, Long actorId) {
        Booking booking = bookingRepository.findDetailed(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
        if (booking.isGrouped()) {
            return confirmGroupAfterPayment(booking.getGroupReference(), paymentId, paidAmount, actorType, actorId);
        }
        Seat seat = seatRepository.findByIdForUpdate(booking.getSeat().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Seat", booking.getSeat().getId()));
        // Re-read under the seat lock: the lifecycle job may have expired the hold meanwhile.
        entityManager.flush(); // refresh discards unflushed changes
        entityManager.refresh(booking, LockModeType.PESSIMISTIC_WRITE);
        Instant now = clock.instant();
        switch (booking.getStatus()) {
            case CONFIRMED, COMPLETED -> {
                return PaidConfirmation.ALREADY_CONFIRMED;
            }
            case CANCELLED -> {
                return PaidConfirmation.SEAT_LOST;
            }
            case EXPIRED -> {
                // Release other stale holds first (as booking creation does), then the seat and the student's
                // slot in this hall must still be free for these dates.
                expireStaleHolds(seat.getId(), now);
                if (bookingRepository.existsOverlapping(seat.getId(), booking.getStartDate(), booking.getEndDate(),
                        BookingStatus.OCCUPYING)
                        || bookingRepository.existsUserOverlap(booking.getUserId(), booking.getStudyHall().getId(),
                        booking.getStartDate(), booking.getEndDate(), now)) {
                    return PaidConfirmation.SEAT_LOST;
                }
            }
            default -> {
                // PENDING (even past its hold): its row still occupies the seat, nobody else could book it.
            }
        }
        PaidConfirmation refused = checkPriceAndCoupon(booking, booking.getTotalPrice(), paidAmount, now);
        if (refused != null) {
            return refused;
        }
        BookingStatus previous = booking.getStatus();
        booking.confirmAfterPayment(now);
        bookingRepository.saveAndFlush(booking);
        recordStatus(booking, previous, actorType, actorId, paymentId, actorType == ActorType.VENDOR
                ? "Payment collected at the hall and confirmed by the vendor" : "Payment received");
        enrollmentService.recordConfirmedBooking(booking);
        publish(booking, "BOOKING_CONFIRMED", "Booking " + booking.getBookingReference() + " confirmed by payment");
        return PaidConfirmation.CONFIRMED;
    }

    /**
     * One payment pays every seat of the group: all seats still part of it are confirmed together, or none is
     * (SEAT_LOST → the caller refunds the whole payment). Seats are locked in ID order, as at creation.
     */
    private PaidConfirmation confirmGroupAfterPayment(String groupReference, Long paymentId, BigDecimal paidAmount,
                                                      ActorType actorType, Long actorId) {
        List<Booking> members = bookingRepository.findByGroupReferenceOrderByIdAsc(groupReference);
        List<Booking> bySeat = members.stream().sorted(Comparator.comparing(b -> b.getSeat().getId())).toList();
        for (Booking member : bySeat) {
            seatRepository.findByIdForUpdate(member.getSeat().getId());
        }
        entityManager.flush();
        members.forEach(member -> entityManager.refresh(member, LockModeType.PESSIMISTIC_WRITE)); // in ID order
        Instant now = clock.instant();

        if (members.stream().allMatch(b -> b.getStatus() == BookingStatus.CONFIRMED
                || b.getStatus() == BookingStatus.COMPLETED || b.getStatus() == BookingStatus.CANCELLED)
                && members.stream().anyMatch(b -> b.getStatus() != BookingStatus.CANCELLED)) {
            return PaidConfirmation.ALREADY_CONFIRMED;
        }
        // The payment's amount covered every seat that was still held when it was created: if any of them was
        // cancelled since, or lost to someone else after expiring, the group can't be confirmed as paid.
        for (Booking member : members) {
            switch (member.getStatus()) {
                case CANCELLED -> {
                    return PaidConfirmation.SEAT_LOST;
                }
                case EXPIRED -> {
                    expireStaleHolds(member.getSeat().getId(), now);
                    if (bookingRepository.existsOverlapping(member.getSeat().getId(), member.getStartDate(),
                            member.getEndDate(), BookingStatus.OCCUPYING)
                            || bookingRepository.existsUserOverlapOutsideGroup(member.getUserId(),
                            member.getStudyHall().getId(), member.getStartDate(), member.getEndDate(), now,
                            groupReference)) {
                        return PaidConfirmation.SEAT_LOST;
                    }
                }
                default -> {
                    // PENDING (even past its hold) still occupies its seat; CONFIRMED stays as it is.
                }
            }
        }
        BigDecimal price = members.stream().map(Booking::getTotalPrice).reduce(BigDecimal.ZERO, BigDecimal::add);
        PaidConfirmation refused = checkPriceAndCoupon(members.get(0), price, paidAmount, now);
        if (refused != null) {
            return refused;
        }
        for (Booking member : members) {
            if (member.getStatus() == BookingStatus.CONFIRMED || member.getStatus() == BookingStatus.COMPLETED) {
                continue;
            }
            BookingStatus previous = member.getStatus();
            member.confirmAfterPayment(now);
            bookingRepository.saveAndFlush(member);
            recordStatus(member, previous, actorType, actorId, paymentId, actorType == ActorType.VENDOR
                    ? "Group payment collected at the hall and confirmed by the vendor" : "Group payment received");
            enrollmentService.recordConfirmedBooking(member);
            publish(member, "BOOKING_CONFIRMED", "Booking " + member.getBookingReference() + " confirmed by payment");
        }
        return PaidConfirmation.CONFIRMED;
    }

    /**
     * The money must match what the booking costs now (its coupon may have been changed after this payment was
     * started), and a coupon use that was given back when the hold lapsed must still be available.
     */
    private PaidConfirmation checkPriceAndCoupon(Booking primary, BigDecimal price, BigDecimal paidAmount, Instant now) {
        if (paidAmount != null && price.compareTo(paidAmount) != 0) {
            return PaidConfirmation.PRICE_CHANGED;
        }
        return coupons.canStillRedeem(primary, now) ? null : PaidConfirmation.COUPON_UNAVAILABLE;
    }

    // ── Seat holds of a booking being paid for ─────────────────────────────────

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Booking> lockForPayment(Long primaryBookingId) {
        Booking primary = bookingRepository.findDetailed(primaryBookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking", primaryBookingId));
        List<Booking> members = primary.isGrouped()
                ? bookingRepository.findByGroupReferenceOrderByIdAsc(primary.getGroupReference()) : List.of(primary);
        entityManager.flush();
        members.forEach(member -> entityManager.refresh(member, LockModeType.PESSIMISTIC_WRITE));
        return members;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void holdForOnlinePayment(Long primaryBookingId, Instant until) {
        lockForPayment(primaryBookingId).forEach(booking -> booking.holdForOnlinePayment(until));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void holdForPayAtHall(Long primaryBookingId, Instant until) {
        lockForPayment(primaryBookingId).forEach(booking -> booking.holdForPayAtHall(until));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void endOnlinePaymentHold(Long primaryBookingId) {
        lockForPayment(primaryBookingId).forEach(Booking::endOnlinePaymentHold);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void releaseCheckedHold(Long primaryBookingId) {
        List<Booking> members = lockForPayment(primaryBookingId);
        Instant now = clock.instant();
        // Not lapsed (a retry or Pay at Hall started meanwhile): it is asked again when that hold runs out.
        members.stream().filter(b -> b.isHoldExpired(now)).forEach(Booking::paymentChecked);
        expireLapsed(members, "Seat released: the online payment did not succeed and the hold time is over");
    }

    @Override
    @Transactional(readOnly = true)
    public List<Long> findHoldsAwaitingPaymentCheck(int batchSize) {
        return bookingRepository.findHoldsAwaitingPaymentCheck(clock.instant(), PageRequest.of(0, batchSize));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void expirePayAtHallHold(Long primaryBookingId) {
        List<Booking> members = lockForPayment(primaryBookingId);
        members.stream().filter(b -> b.getHoldType() == HoldType.PAY_AT_HALL)
                .forEach(b -> b.holdForPayAtHall(clock.instant()));
        expireLapsed(members, PAY_AT_HALL_LAPSED);
    }

    private static final String PAY_AT_HALL_LAPSED = "Seat released: not paid at the hall in time";

    private void expireLapsed(List<Booking> members, String reason) {
        Instant now = clock.instant();
        for (Booking booking : members) {
            if (booking.isHoldExpired(now) && !booking.isPaymentCheckPending()) {
                booking.expire();
                bookingRepository.saveAndFlush(booking);
                recordStatus(booking, BookingStatus.PENDING, ActorType.SYSTEM, null, null, reason);
                publish(booking, "BOOKING_EXPIRED", "Seat hold for booking " + booking.getBookingReference() + " expired");
            }
        }
    }

    /** Student changes the coupon of a held booking ({@code code} null = remove it). One use covers a whole group. */
    @Override
    @Transactional
    public BookingResponse changeCoupon(Long userId, Long bookingId, String code) {
        Booking asked = ownBooking(userId, bookingId);
        List<Booking> members = lockForPayment(paymentBookingId(bookingId));
        Instant now = clock.instant();
        if (members.stream().anyMatch(b -> b.getStatus() != BookingStatus.PENDING || b.isHoldExpired(now))) {
            throw new BusinessRuleException("BOOKING_NOT_PAYABLE", "The coupon can only be changed while your seat is held for payment");
        }
        if (paymentRepository.findFirstByBookingIdAndStatusIn(members.get(0).getId(), PaymentStatus.OPEN).isPresent()) {
            throw new ConflictException("PAYMENT_ALREADY_PROCESSING",
                    "A payment for this booking is open. Cancel it before changing the coupon.");
        }
        coupons.release(members.get(0).getId(), CouponService.REMOVED);
        List<PriceBreakdown> prices = members.stream().map(pricing::withoutCoupon).toList();
        CouponService.Applied applied = null;
        if (code != null) {
            Booking primary = members.get(0);
            applied = coupons.lockAndApply(code, new CouponService.Basket(userId, primary.getStudyHall().getId(),
                    primary.getPlan(), prices), now);
            prices = applied.prices();
        }
        for (int i = 0; i < members.size(); i++) {
            members.get(i).applyPricing(prices.get(i));
            bookingRepository.saveAndFlush(members.get(i));
        }
        if (applied != null) {
            coupons.reserve(applied, members.get(0), now);
        }
        return withGroup(asked);
    }

    @Override
    @Transactional
    public BookingResponse cancel(Long userId, Long bookingId, String reason) {
        Booking booking = ownBooking(userId, bookingId);
        if (transferRepository.existsByBookingIdAndStatus(bookingId, TransferStatus.PENDING)) {
            throw new ConflictException("TRANSFER_PENDING",
                    "This booking has a transfer request waiting for the hall. Cancel the transfer request first.");
        }
        BookingStatus previous = booking.getStatus();
        String cleanReason = reason == null || reason.isBlank() ? null : reason.trim();
        if (previous == BookingStatus.CONFIRMED && booking.getStartDate().isAfter(today())) {
            cancellationPolicy.requireCancellable(booking);
        }
        booking.cancel(cleanReason, clock.instant(), today());
        bookingRepository.saveAndFlush(booking);
        recordStatus(booking, previous, ActorType.USER, userId, null,
                cleanReason == null ? "Cancelled by the student" : "Cancelled by the student: " + cleanReason);
        publish(booking, "BOOKING_CANCELLED", "Booking " + booking.getBookingReference() + " cancelled");
        if (previous == BookingStatus.PENDING && booking.isGrouped()) {
            // An unpaid group is one checkout: cancelling one held seat releases the others still held with it.
            for (Booking member : bookingRepository.findByGroupReferenceOrderByIdAsc(booking.getGroupReference())) {
                if (!member.getId().equals(booking.getId()) && member.getStatus() == BookingStatus.PENDING) {
                    member.cancel(cleanReason, clock.instant(), today());
                    bookingRepository.saveAndFlush(member);
                    recordStatus(member, BookingStatus.PENDING, ActorType.USER, userId, null,
                            "Cancelled with seat " + booking.getSeat().getSeatNumber() + " (same checkout)");
                }
            }
        }
        return withGroup(booking);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<BookingResponse> myBookings(Long userId, BookingStatus status, Pageable pageable) {
        Pageable safe = PageableSupport.restrictSort(pageable, SORTABLE, DEFAULT_SORT);
        Page<Booking> page = status == null
                ? bookingRepository.findByUserId(userId, safe)
                : bookingRepository.findByUserIdAndStatus(userId, status, safe);
        return PageResponse.from(page, mapper::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public BookingResponse get(AuthenticatedUser caller, Long bookingId) {
        Booking booking = bookingRepository.findDetailed(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
        boolean allowed = caller.isAdmin()
                || (caller.isUser() && booking.getUserId().equals(caller.userId()))
                || (caller.isPartner() && booking.getStudyHall().isOwnedBy(caller.userId())
                    && InchargeGuard.allowsBooking(booking));
        if (!allowed) {
            throw new ResourceNotFoundException("Booking", bookingId);
        }
        return withGroup(booking);
    }

    private BookingResponse withGroup(Booking booking) {
        BookingResponse response = mapper.toResponse(booking);
        return booking.isGrouped()
                ? response.withGroup(mapper.toGroupSummary(bookingRepository.findByGroupReferenceOrderByIdAsc(booking.getGroupReference())))
                : response;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<VendorBookingResponse> vendorBookings(Long vendorId, Long studyHallId, BookingStatus status,
                                                             LocalDate from, LocalDate to, Pageable pageable) {
        if (studyHallId != null) {
            vendorAccess.ownedHall(vendorId, studyHallId);
        } else {
            vendorAccess.vendor(vendorId);
        }
        Specification<Booking> spec = Specification.where(BookingSpecifications.fetchHallAndSeat())
                .and(BookingSpecifications.forVendor(vendorId))
                .and(BookingSpecifications.inInchargeScope(InchargeGuard.current()))
                .and(BookingSpecifications.forHall(studyHallId))
                .and(BookingSpecifications.withStatus(status))
                .and(BookingSpecifications.overlapping(from, to));
        Page<Booking> page = bookingRepository.findAll(spec, PageableSupport.restrictSort(pageable, SORTABLE, DEFAULT_SORT));
        Map<Long, UserSummaryDto> students = lookupStudents(page.getContent().stream().map(Booking::getUserId)
                .collect(Collectors.toSet()));
        // Transfer record of the page's bookings in one query: ownership chains and waiting requests.
        List<Long> ids = page.getContent().stream().map(Booking::getId).toList();
        List<BookingTransfer> transfers = ids.isEmpty() ? List.of()
                : transferRepository.findForBookings(ids, List.of(TransferStatus.APPROVED, TransferStatus.PENDING));
        Map<Long, List<BookingTransfer>> byBooking = transfers.stream()
                .collect(Collectors.groupingBy(t -> t.getBooking().getId()));
        return PageResponse.from(page, booking -> {
            UserSummaryDto s = students.get(booking.getUserId());
            List<BookingTransfer> own = byBooking.getOrDefault(booking.getId(), List.of());
            List<OwnershipChange> chain = BookingTransferService.chain(own);
            return new VendorBookingResponse(mapper.toResponse(booking), s == null ? null
                    : StudentInfo.of(s, fullName(s)), !chain.isEmpty(),
                    own.stream().anyMatch(BookingTransfer::isPending), chain);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<BookingResponse> search(Long studyHallId, Long userId, BookingStatus status, LocalDate from,
                                                LocalDate to, Pageable pageable) {
        Specification<Booking> spec = Specification.where(BookingSpecifications.fetchHallAndSeat())
                .and(BookingSpecifications.forHall(studyHallId))
                .and(BookingSpecifications.forUser(userId))
                .and(BookingSpecifications.withStatus(status))
                .and(BookingSpecifications.overlapping(from, to));
        return PageResponse.from(bookingRepository.findAll(spec,
                PageableSupport.restrictSort(pageable, SORTABLE, DEFAULT_SORT)), mapper::toResponse);
    }

    @Override
    @Transactional
    public int expireHolds(int batchSize) {
        Instant now = clock.instant();
        int expired = 0;
        for (Long id : bookingRepository.findExpiredHoldIds(BookingStatus.PENDING, now, PageRequest.of(0, batchSize))) {
            // Guarded update: a payment that confirmed the booking, or opened online, a moment ago wins.
            if (bookingRepository.expireIfStale(id, now, BookingStatus.PENDING, BookingStatus.EXPIRED) == 1) {
                Booking booking = bookingRepository.findById(id).orElseThrow();
                recordStatus(booking, BookingStatus.PENDING, ActorType.SYSTEM, null, null,
                        booking.getHoldType() == HoldType.PAY_AT_HALL ? PAY_AT_HALL_LAPSED : "Seat hold expired without payment");
                publish(booking, "BOOKING_EXPIRED", "Seat hold for booking " + booking.getBookingReference() + " expired");
                expired++;
            }
        }
        return expired;
    }

    @Override
    @Transactional
    public int completeFinished(int batchSize) {
        List<Booking> finished = bookingRepository.findFinished(BookingStatus.CONFIRMED, today(), PageRequest.of(0, batchSize));
        finished.forEach(booking -> {
            booking.complete();
            recordStatus(booking, BookingStatus.CONFIRMED, ActorType.SYSTEM, null, null, "Booking period ended");
            publish(booking, "BOOKING_COMPLETED", "Booking " + booking.getBookingReference() + " completed");
        });
        return finished.size();
    }

    /**
     * Releases PENDING holds on this seat whose hold time has passed. Caller holds the seat row lock.
     * Row by row with a guarded update (not one bulk update), so each booking that really changed here, and
     * only those, gets a history row: if the lifecycle job expired one meanwhile, the guarded update matches
     * nothing and that job records it instead.
     */
    private void expireStaleHolds(Long seatId, Instant now) {
        for (Long id : bookingRepository.findStaleHoldIds(seatId, now, BookingStatus.PENDING)) {
            if (bookingRepository.expireIfStale(id, now, BookingStatus.PENDING, BookingStatus.EXPIRED) == 1) {
                events.publishEvent(BookingStatusChangedEvent.of(id, BookingStatus.PENDING, BookingStatus.EXPIRED,
                        ActorType.SYSTEM, null, "Seat hold expired without payment"));
            }
        }
    }

    private void recordStatus(Booking booking, BookingStatus previous, ActorType actorType, Long actorId,
                              Long paymentId, String reason) {
        events.publishEvent(new BookingStatusChangedEvent(booking.getId(), previous, booking.getStatus(), actorType,
                actorId, paymentId, reason));
    }

    private Booking ownBooking(Long userId, Long bookingId) {
        return bookingRepository.findDetailed(bookingId)
                .filter(b -> b.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Booking", bookingId));
    }

    private void validateDates(BookingPlan plan, LocalDate start, LocalDate end, LocalDate today) {
        if (start.isBefore(today)) {
            throw new BusinessRuleException("INVALID_DATE_RANGE", "Bookings cannot start in the past");
        }
        if (end.isBefore(start)) {
            throw new BusinessRuleException("INVALID_DATE_RANGE", "End date must not be before start date");
        }
        if (plan == BookingPlan.DAILY && Booking.daysBetween(start, end) > properties.maxDays()) {
            throw new BusinessRuleException("INVALID_DATE_RANGE",
                    "A daily booking can be at most " + properties.maxDays() + " days; use a MONTHLY plan");
        }
        if (start.isAfter(today.plusDays(properties.maxAdvanceDays()))) {
            throw new BusinessRuleException("INVALID_DATE_RANGE",
                    "Bookings can start at most " + properties.maxAdvanceDays() + " days in advance");
        }
    }

    Map<Long, UserSummaryDto> lookupStudents(Set<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        try {
            return userServiceClient.findUsers(userIds).stream()
                    .collect(Collectors.toMap(UserSummaryDto::userId, Function.identity(), (a, b) -> a));
        } catch (SpaczException ex) {
            log.warn("Student details unavailable: {}", ex.getMessage());
            return Map.of();
        }
    }

    static String fullName(UserSummaryDto s) {
        return s.lastName() == null ? s.firstName() : s.firstName() + " " + s.lastName();
    }

    private void publish(Booking booking, String type, String description) {
        events.publishEvent(new BookingActivityEvent(booking.getUserId(), type, description, booking.getId()));
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(properties.zone()));
    }

    /** "GRP-" + 10 characters: fits bookings.group_reference (20). */
    static String newGroupReference() {
        return "GRP-" + newReference().substring(4);
    }

    static String newReference() {
        StringBuilder reference = new StringBuilder("SPZ-");
        for (int i = 0; i < 10; i++) {
            reference.append(REFERENCE_ALPHABET[RANDOM.nextInt(REFERENCE_ALPHABET.length)]);
        }
        return reference.toString();
    }
}
