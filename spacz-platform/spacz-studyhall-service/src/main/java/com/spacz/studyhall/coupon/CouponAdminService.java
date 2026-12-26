package com.spacz.studyhall.coupon;

import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.client.dto.UserSummaryDto;
import com.spacz.studyhall.coupon.CouponViews.AdminCoupon;
import com.spacz.studyhall.coupon.CouponViews.CouponRequest;
import com.spacz.studyhall.coupon.CouponViews.HallRef;
import com.spacz.studyhall.coupon.CouponViews.RedemptionView;
import com.spacz.studyhall.coupon.CouponViews.State;
import com.spacz.studyhall.coupon.CouponViews.StudentCoupon;
import com.spacz.studyhall.coupon.CouponViews.VendorCoupon;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.exception.ConflictException;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.exception.SpaczException;
import com.spacz.studyhall.repository.BookingRepository;
import com.spacz.studyhall.repository.StudyHallRepository;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Coupon management for admins, and the read-only coupon views of partners and students. */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponAdminService {

    private final CouponRepository coupons;
    private final CouponRedemptionRepository redemptions;
    private final CouponService couponService;
    private final StudyHallRepository halls;
    private final BookingRepository bookings;
    private final UserServiceClient users;
    private final Clock clock;

    // ── Admin ────────────────────────────────────────────────────────────────

    /** {@code state} null = everything except archived coupons. */
    @Transactional(readOnly = true)
    public PageResponse<AdminCoupon> search(String text, State state, Long studyHallId, Pageable pageable) {
        Instant now = clock.instant();
        Page<Coupon> page = coupons.findAll((root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (text != null && !text.isBlank()) {
                String like = "%" + text.trim().toLowerCase(Locale.ENGLISH).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                p.add(cb.or(cb.like(cb.lower(root.get("code")), like, '\\'), cb.like(cb.lower(root.get("title")), like, '\\')));
            }
            p.add(cb.equal(root.get("archived"), state == State.ARCHIVED));
            if (state != null && state != State.ARCHIVED) {
                switch (state) {
                    case INACTIVE -> {
                        p.add(cb.isFalse(root.get("active")));
                        p.add(cb.greaterThan(root.<Instant>get("expiresAt"), now));
                    }
                    case EXPIRED -> p.add(cb.lessThanOrEqualTo(root.<Instant>get("expiresAt"), now));
                    case SCHEDULED -> {
                        p.add(cb.isTrue(root.get("active")));
                        p.add(cb.greaterThan(root.<Instant>get("startsAt"), now));
                    }
                    default -> { // ACTIVE and EXHAUSTED: live, told apart by their use
                        p.add(cb.isTrue(root.get("active")));
                        p.add(cb.lessThanOrEqualTo(root.<Instant>get("startsAt"), now));
                        p.add(cb.greaterThan(root.<Instant>get("expiresAt"), now));
                        var used = query.subquery(Long.class);
                        var r = used.from(CouponRedemption.class);
                        used.select(cb.count(r)).where(cb.equal(r.get("couponId"), root.get("id")),
                                cb.equal(r.get("status"), RedemptionStatus.REDEEMED));
                        Predicate full = cb.and(cb.isNotNull(root.get("totalUsageLimit")),
                                cb.greaterThanOrEqualTo(used, root.get("totalUsageLimit").as(Long.class)));
                        p.add(state == State.EXHAUSTED ? full : cb.not(full));
                    }
                }
            }
            if (studyHallId != null) {
                p.add(cb.or(cb.isTrue(root.get("allHalls")), cb.isMember(studyHallId, root.<Collection<Long>>get("hallIds"))));
            }
            return cb.and(p.toArray(Predicate[]::new));
        }, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.DESC, "id")));
        Map<Long, Usage> usage = usage(page.getContent(), null);
        Map<Long, HallRef> names = hallNames(page.getContent());
        return PageResponse.from(page, c -> adminView(c, usage.get(c.getId()), names, now));
    }

    @Transactional(readOnly = true)
    public AdminCoupon get(Long id) {
        return adminView(find(id));
    }

    @Transactional
    public AdminCoupon create(CouponRequest request) {
        String code = CouponService.normalize(request.code());
        if (coupons.existsByCode(code)) {
            throw new ConflictException("COUPON_CODE_EXISTS", "The code " + code + " is already used by another coupon");
        }
        if (!request.expiresAt().isAfter(clock.instant())) {
            throw new BusinessRuleException("COUPON_ALREADY_EXPIRED", "The expiry must be in the future");
        }
        Coupon coupon = new Coupon();
        coupon.setCode(code);
        coupon.setCreatedBy(request.adminId());
        apply(coupon, request);
        return adminView(coupons.saveAndFlush(coupon));
    }

    /** The code is fixed once somebody has used the coupon: it is part of their booking's record. */
    @Transactional
    public AdminCoupon update(Long id, CouponRequest request) {
        Coupon coupon = coupons.findByIdForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Coupon", id));
        requireNotArchived(coupon);
        String code = CouponService.normalize(request.code());
        if (!code.equals(coupon.getCode())) {
            if (redemptions.existsByCouponId(id)) {
                throw new ConflictException("COUPON_CODE_LOCKED", "This coupon has been used, so its code can't be changed");
            }
            if (coupons.existsByCode(code)) {
                throw new ConflictException("COUPON_CODE_EXISTS", "The code " + code + " is already used by another coupon");
            }
            coupon.setCode(code);
        }
        apply(coupon, request);
        return adminView(coupons.saveAndFlush(coupon));
    }

    @Transactional
    public AdminCoupon setActive(Long id, boolean active, Long adminId) {
        Coupon coupon = coupons.findByIdForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Coupon", id));
        requireNotArchived(coupon);
        coupon.setActive(active);
        coupon.setUpdatedBy(adminId);
        return adminView(coupons.saveAndFlush(coupon));
    }

    /** "Delete": hidden and unusable from now on, but bookings and redemptions that used it keep their record. */
    @Transactional
    public AdminCoupon archive(Long id, Long adminId) {
        Coupon coupon = coupons.findByIdForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Coupon", id));
        coupon.setArchived(true);
        coupon.setActive(false);
        coupon.setUpdatedBy(adminId);
        return adminView(coupons.saveAndFlush(coupon));
    }

    @Transactional(readOnly = true)
    public PageResponse<RedemptionView> adminRedemptions(Long couponId, Long userId, RedemptionStatus status, Pageable pageable) {
        if (couponId != null) {
            find(couponId);
        }
        return redemptions(redemptions.search(couponId, null, null, userId, status, unsorted(pageable)), true);
    }

    private void apply(Coupon c, CouponRequest r) {
        Set<Long> hallIds = r.studyHallIds() == null ? Set.of() : r.studyHallIds();
        if (halls.findAllById(hallIds).size() != hallIds.size()) {
            throw new BusinessRuleException("STUDY_HALL_NOT_FOUND", "One of the chosen study halls does not exist");
        }
        c.setTitle(r.title().trim());
        c.setDescription(r.description() == null || r.description().isBlank() ? null : r.description().trim());
        c.setDiscountType(r.discountType());
        c.setDiscountValue(r.discountValue());
        c.setMaxDiscount(r.discountType() == Coupon.DiscountType.PERCENTAGE ? r.maxDiscount() : null);
        c.setMinBookingAmount(r.minBookingAmount());
        c.setStartsAt(r.startsAt());
        c.setExpiresAt(r.expiresAt());
        c.setTotalUsageLimit(r.totalUsageLimit());
        c.setPerUserLimit(r.perUserLimit());
        c.setApplicablePlan(r.applicablePlan());
        c.setAllHalls(hallIds.isEmpty());
        c.getHallIds().retainAll(hallIds);
        c.getHallIds().addAll(hallIds);
        if (r.active() != null) {
            c.setActive(r.active());
        }
        c.setUpdatedBy(r.adminId());
    }

    private Coupon find(Long id) {
        return coupons.findById(id).orElseThrow(() -> new ResourceNotFoundException("Coupon", id));
    }

    private static void requireNotArchived(Coupon coupon) {
        if (coupon.isArchived()) {
            throw new ConflictException("COUPON_ARCHIVED", "This coupon was deleted and can't be changed");
        }
    }

    // ── Partner (read only, own halls only) ──────────────────────────────────

    /** Coupons valid at one of the partner's halls, plus ended ones that were used there. */
    @Transactional(readOnly = true)
    public List<VendorCoupon> vendorCoupons(Long vendorId, Long studyHallId) {
        Map<Long, HallRef> own = ownHalls(vendorId, studyHallId);
        List<Coupon> all = coupons.findAll(Sort.by(Sort.Direction.DESC, "id"));
        Map<Long, Usage> usage = usage(all, vendorId);
        Instant now = clock.instant();
        return all.stream()
                .filter(c -> c.isAllHalls() || c.getHallIds().stream().anyMatch(own::containsKey))
                .filter(c -> (!c.isArchived() && !c.isExpired(now) && c.isActive()) || redeemed(usage.get(c.getId())) > 0)
                .map(c -> vendorView(c, usage.get(c.getId()), own, now))
                .sorted(Comparator.comparing((VendorCoupon v) -> v.state() == State.ACTIVE ? 0 : v.state() == State.SCHEDULED ? 1 : 2))
                .toList();
    }

    @Transactional(readOnly = true)
    public VendorCoupon vendorCoupon(Long vendorId, Long couponId) {
        return vendorCoupons(vendorId, null).stream().filter(c -> c.id().equals(couponId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Coupon", couponId));
    }

    /** Only uses that led to a booking: who is still paying is not the partner's business yet. */
    @Transactional(readOnly = true)
    public PageResponse<RedemptionView> vendorRedemptions(Long vendorId, Long couponId, Long studyHallId, Pageable pageable) {
        return redemptions(redemptions.search(couponId, vendorId, studyHallId, null, RedemptionStatus.REDEEMED,
                unsorted(pageable)), false);
    }

    private Map<Long, HallRef> ownHalls(Long vendorId, Long studyHallId) {
        return halls.findByVendor_VendorId(vendorId, Pageable.unpaged()).stream()
                .filter(h -> studyHallId == null || h.getId().equals(studyHallId))
                .collect(Collectors.toMap(StudyHall::getId, h -> new HallRef(h.getId(), h.getName(), h.getCity())));
    }

    private VendorCoupon vendorView(Coupon c, Usage u, Map<Long, HallRef> own, Instant now) {
        return new VendorCoupon(c.getId(), c.getCode(), c.getTitle(), c.getDescription(), c.getDiscountType(),
                c.getDiscountValue(), c.getMaxDiscount(), c.getMinBookingAmount(), c.getStartsAt(), c.getExpiresAt(),
                c.getApplicablePlan(), c.isAllHalls(),
                (c.isAllHalls() ? own.values().stream() : c.getHallIds().stream().map(own::get).filter(Objects::nonNull))
                        .sorted(Comparator.comparing(HallRef::name)).toList(),
                state(c, null, now), redeemed(u), u == null ? BigDecimal.ZERO : u.discount);
    }

    // ── Student ──────────────────────────────────────────────────────────────

    /**
     * Live coupons for a checkout, usable ones first; the others say why they can't be used. Without a hall (the
     * general coupon list), only what is known without one is checked.
     */
    @Transactional(readOnly = true)
    public List<StudentCoupon> available(Long userId, Long studyHallId, BookingPlan plan, BigDecimal amount) {
        Instant now = clock.instant();
        return coupons.findLive(now).stream()
                .filter(c -> studyHallId == null || c.appliesToHall(studyHallId))
                .map(c -> studentView(c, userId, studyHallId, plan, amount, now))
                .sorted(Comparator.comparing(StudentCoupon::eligible).reversed()
                        .thenComparing(StudentCoupon::estimatedDiscount, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    private StudentCoupon studentView(Coupon c, Long userId, Long studyHallId, BookingPlan plan, BigDecimal amount, Instant now) {
        String why = null;
        try {
            couponService.requireUsable(c, userId, studyHallId, plan, amount, now);
        } catch (BusinessRuleException e) {
            why = e.getMessage();
        }
        return new StudentCoupon(c.getId(), c.getCode(), c.getTitle(), c.getDescription(), c.getDiscountType(),
                c.getDiscountValue(), c.getMaxDiscount(), c.getMinBookingAmount(), c.getExpiresAt(), c.getApplicablePlan(),
                c.isAllHalls(), why == null, why, amount == null || why != null ? null : CouponService.discountFor(c, amount));
    }

    // ── Views ────────────────────────────────────────────────────────────────

    private static final class Usage {
        private long redeemed;
        private long users;
        private BigDecimal discount = BigDecimal.ZERO;
    }

    private Map<Long, Usage> usage(List<Coupon> of, Long vendorId) {
        Map<Long, Usage> result = new HashMap<>();
        if (of.isEmpty()) {
            return result;
        }
        for (CouponRedemptionRepository.Usage row : redemptions.usage(of.stream().map(Coupon::getId).toList(), vendorId)) {
            if (row.getStatus() == RedemptionStatus.REDEEMED) {
                Usage u = result.computeIfAbsent(row.getCouponId(), k -> new Usage());
                u.redeemed = row.getUses();
                u.users = row.getUsers();
                u.discount = row.getDiscount();
            }
        }
        return result;
    }

    private static long redeemed(Usage u) {
        return u == null ? 0 : u.redeemed;
    }

    private AdminCoupon adminView(Coupon c) {
        return adminView(c, usage(List.of(c), null).get(c.getId()), hallNames(List.of(c)), clock.instant());
    }

    private AdminCoupon adminView(Coupon c, Usage u, Map<Long, HallRef> names, Instant now) {
        long taken = redemptions.countUses(c.getId(), null, now, -1L); // redeemed + being paid for right now
        long used = redeemed(u);
        return new AdminCoupon(c.getId(), c.getCode(), c.getTitle(), c.getDescription(), c.getDiscountType(),
                c.getDiscountValue(), c.getMaxDiscount(), c.getMinBookingAmount(), c.getStartsAt(), c.getExpiresAt(),
                c.getTotalUsageLimit(), c.getPerUserLimit(), c.getApplicablePlan(), c.isAllHalls(),
                c.getHallIds().stream().map(names::get).filter(Objects::nonNull)
                        .sorted(Comparator.comparing(HallRef::name)).toList(),
                c.isActive(), c.isArchived(), state(c, used, now), used, Math.max(0, taken - used), u == null ? 0 : u.users,
                c.getTotalUsageLimit() == null ? null : Math.max(0, c.getTotalUsageLimit() - taken),
                u == null ? BigDecimal.ZERO : u.discount, c.getCreatedAt(), c.getUpdatedAt());
    }

    private static State state(Coupon c, Long used, Instant now) {
        if (c.isArchived()) {
            return State.ARCHIVED;
        }
        if (c.isExpired(now)) {
            return State.EXPIRED;
        }
        if (!c.isActive()) {
            return State.INACTIVE;
        }
        if (!c.isStarted(now)) {
            return State.SCHEDULED;
        }
        return used != null && c.getTotalUsageLimit() != null && used >= c.getTotalUsageLimit() ? State.EXHAUSTED : State.ACTIVE;
    }

    private Map<Long, HallRef> hallNames(List<Coupon> of) {
        Set<Long> ids = of.stream().flatMap(c -> c.getHallIds().stream()).collect(Collectors.toCollection(LinkedHashSet::new));
        return halls.findAllById(ids).stream()
                .collect(Collectors.toMap(StudyHall::getId, h -> new HallRef(h.getId(), h.getName(), h.getCity())));
    }

    private PageResponse<RedemptionView> redemptions(Page<CouponRedemption> page, boolean forAdmin) {
        Map<Long, Booking> byId = bookings.findAllById(page.map(CouponRedemption::getBookingId).toSet()).stream()
                .collect(Collectors.toMap(Booking::getId, Function.identity()));
        Map<Long, UserSummaryDto> students = students(page.map(CouponRedemption::getUserId).toSet());
        return PageResponse.from(page, r -> {
            Booking b = byId.get(r.getBookingId());
            UserSummaryDto s = students.get(r.getUserId());
            return new RedemptionView(r.getId(), r.getCouponId(), r.getCouponCode(), r.getStatus(), r.getBookingId(),
                    b.getBookingReference(), b.getStatus(), r.getStudyHallId(), b.getStudyHall().getName(), r.getVendorId(),
                    r.getUserId(), s == null ? null : (s.firstName() + (s.lastName() == null ? "" : " " + s.lastName())),
                    forAdmin && s != null ? s.phone() : null, r.getOriginalAmount(), r.getDiscountAmount(),
                    r.getFinalAmount(), forAdmin ? r.getPaymentId() : null, r.getReservedAt(), r.getRedeemedAt(),
                    r.getReleasedAt(), r.getReleaseReason());
        });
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

    private static Pageable unsorted(Pageable p) {
        return PageRequest.of(p.getPageNumber(), p.getPageSize());
    }
}
