package com.spacz.studyhall.insights;

import com.spacz.studyhall.config.BookingProperties;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.entity.SeatStatus;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.payment.ledger.PaymentTransaction;
import com.spacz.studyhall.payment.ledger.TransactionStatus;
import com.spacz.studyhall.payment.ledger.TransactionType;
import com.spacz.studyhall.repository.BookingRepository;
import com.spacz.studyhall.repository.SeatRepository;
import com.spacz.studyhall.repository.StudyHallRepository;
import com.spacz.studyhall.service.support.CommissionPolicy;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Admin insights from the real ledger and bookings. Revenue follows the existing ledger rules: money that
 * actually arrived (PAYMENT transactions) minus refunds (completed and pending), by the business-day of the
 * transaction. SPACZ earnings = commission (hall / vendor / platform percentage on seat price - discount)
 * + platform charges + taxes of the paid bookings, reversed for refunded ones.
 */
@Service
@RequiredArgsConstructor
public class InsightsService {

    private static final int MAX_DAYS = 366;

    private final EntityManager entityManager;
    private final BookingRepository bookingRepository;
    private final StudyHallRepository studyHallRepository;
    private final SeatRepository seatRepository;
    private final CommissionPolicy commissionPolicy;
    private final BookingProperties bookingProperties;
    private final Clock clock;

    public record RevenueDay(LocalDate date, long payments, BigDecimal collected, BigDecimal refunded,
                             BigDecimal net, BigDecimal commission, BigDecimal platformCharges, BigDecimal taxes,
                             BigDecimal spaczEarnings) {
    }

    public record RevenueReport(LocalDate from, LocalDate to, String currency, RevenueDay totals,
                                List<RevenueDay> days, Instant generatedAt) {
    }

    public record CountByKey(String key, long count) {
    }

    public record BookingDay(LocalDate date, long created, long confirmed, long cancelled, long expired) {
    }

    public record BookingReport(LocalDate from, LocalDate to, long total, List<CountByKey> byStatus,
                                List<CountByKey> byPlan, List<BookingDay> days, Instant generatedAt) {
    }

    public record HallPerformance(Long studyHallId, String name, String city, String status, Long vendorId,
                                  String vendorName, long seats, long bookings, long confirmedBookings,
                                  long cancelledBookings, long occupiedToday, double occupancyTodayPercent,
                                  BigDecimal netRevenue, BigDecimal commissionPercent) {
    }

    public record HallReport(LocalDate from, LocalDate to, List<HallPerformance> halls, Instant generatedAt) {
    }

    // ── Revenue ─────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public RevenueReport revenue(LocalDate from, LocalDate to) {
        Range range = range(from, to);
        List<PaymentTransaction> transactions = transactions(range);
        Map<Long, Booking> bookings = bookingsById(transactions.stream().map(PaymentTransaction::getBookingId)
                .collect(Collectors.toSet()));

        Map<LocalDate, Acc> byDay = new LinkedHashMap<>();
        for (LocalDate d = range.from; !d.isAfter(range.to); d = d.plusDays(1)) {
            byDay.put(d, new Acc());
        }
        for (PaymentTransaction t : transactions) {
            Acc acc = byDay.get(LocalDate.ofInstant(t.getOccurredAt(), zone()));
            if (acc == null) continue;
            Booking booking = bookings.get(t.getBookingId());
            BigDecimal commission = BigDecimal.ZERO, fees = BigDecimal.ZERO, taxes = BigDecimal.ZERO;
            if (booking != null) {
                // A multi-seat payment (or its full refund) covers every seat of the group.
                List<Booking> covered = booking.isGrouped() && t.getAmount().compareTo(nz(booking.getTotalPrice())) > 0
                        ? bookingRepository.findByGroupReferenceOrderByIdAsc(booking.getGroupReference()) : List.of(booking);
                BigDecimal total = BigDecimal.ZERO;
                for (Booking b : covered) {
                    BigDecimal seatRevenue = nz(b.getBaseAmount()).subtract(nz(b.getDiscountAmount()));
                    commission = commission.add(commissionPolicy.commission(seatRevenue, booking.getStudyHall()));
                    fees = fees.add(nz(b.getPlatformCharges()));
                    taxes = taxes.add(nz(b.getTaxAmount()));
                    total = total.add(nz(b.getTotalPrice()));
                }
                if (t.getType() == TransactionType.REFUND && total.signum() > 0 && t.getAmount().compareTo(total) < 0) {
                    BigDecimal part = t.getAmount().divide(total, 10, RoundingMode.HALF_UP);
                    commission = commission.multiply(part);
                    fees = fees.multiply(part);
                    taxes = taxes.multiply(part);
                }
            }
            if (t.getType() == TransactionType.PAYMENT) {
                acc.payments++;
                acc.collected = acc.collected.add(t.getAmount());
                acc.commission = acc.commission.add(commission);
                acc.fees = acc.fees.add(fees);
                acc.taxes = acc.taxes.add(taxes);
            } else {
                // A refund also returns SPACZ's share of it (in proportion, for a partial refund).
                acc.refunded = acc.refunded.add(t.getAmount());
                acc.commission = acc.commission.subtract(commission);
                acc.fees = acc.fees.subtract(fees);
                acc.taxes = acc.taxes.subtract(taxes);
            }
        }
        List<RevenueDay> days = byDay.entrySet().stream().map(e -> e.getValue().toDay(e.getKey())).toList();
        Acc total = new Acc();
        byDay.values().forEach(total::add);
        return new RevenueReport(range.from, range.to, "INR", total.toDay(null), days, clock.instant());
    }

    // ── Bookings ────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public BookingReport bookings(LocalDate from, LocalDate to) {
        Range range = range(from, to);
        List<Booking> bookings = bookingsCreated(range);
        Map<BookingStatus, Long> byStatus = new EnumMap<>(BookingStatus.class);
        Map<String, Long> byPlan = new LinkedHashMap<>();
        Map<LocalDate, long[]> byDay = new LinkedHashMap<>();
        for (LocalDate d = range.from; !d.isAfter(range.to); d = d.plusDays(1)) {
            byDay.put(d, new long[4]);
        }
        for (Booking b : bookings) {
            byStatus.merge(b.getStatus(), 1L, Long::sum);
            byPlan.merge(b.getPlan().name(), 1L, Long::sum);
            long[] day = byDay.get(LocalDate.ofInstant(b.getCreatedAt(), zone()));
            if (day == null) continue;
            day[0]++;
            switch (b.getStatus()) {
                case CONFIRMED, COMPLETED -> day[1]++;
                case CANCELLED -> day[2]++;
                case EXPIRED -> day[3]++;
                default -> { }
            }
        }
        return new BookingReport(range.from, range.to, bookings.size(),
                byStatus.entrySet().stream().map(e -> new CountByKey(e.getKey().name(), e.getValue())).toList(),
                byPlan.entrySet().stream().map(e -> new CountByKey(e.getKey(), e.getValue())).toList(),
                byDay.entrySet().stream().map(e -> new BookingDay(e.getKey(), e.getValue()[0], e.getValue()[1],
                        e.getValue()[2], e.getValue()[3])).toList(),
                clock.instant());
    }

    // ── Study hall performance (operational report) ─────────────────────────────────────────────

    @Transactional(readOnly = true)
    public HallReport halls(LocalDate from, LocalDate to) {
        Range range = range(from, to);
        LocalDate today = LocalDate.now(clock.withZone(zone()));
        List<StudyHall> halls = studyHallRepository.findAll();
        Map<Long, List<Booking>> bookingsByHall = bookingsCreated(range).stream()
                .collect(Collectors.groupingBy(b -> b.getStudyHall().getId()));
        Map<Long, BigDecimal> netByHall = new HashMap<>();
        for (PaymentTransaction t : transactions(range)) {
            BigDecimal signed = t.getType() == TransactionType.PAYMENT ? t.getAmount() : t.getAmount().negate();
            netByHall.merge(t.getStudyHallId(), signed, BigDecimal::add);
        }
        Map<Long, Long> occupiedToday = bookingRepository.findAll((root, q, cb) -> cb.and(
                        cb.equal(root.get("status"), BookingStatus.CONFIRMED),
                        cb.lessThanOrEqualTo(root.get("startDate"), today),
                        cb.greaterThanOrEqualTo(root.get("endDate"), today)))
                .stream().collect(Collectors.groupingBy(b -> b.getStudyHall().getId(), Collectors.counting()));

        List<HallPerformance> rows = new ArrayList<>();
        for (StudyHall hall : halls) {
            List<Booking> hallBookings = bookingsByHall.getOrDefault(hall.getId(), List.of());
            long seats = seatRepository.countByStudyHallIdAndStatus(hall.getId(), SeatStatus.AVAILABLE)
                    + seatRepository.countByStudyHallIdAndStatus(hall.getId(), SeatStatus.RESERVED);
            long occupied = occupiedToday.getOrDefault(hall.getId(), 0L);
            double occupancy = seats == 0 ? 0 : Math.round(occupied * 1000.0 / seats) / 10.0;
            rows.add(new HallPerformance(hall.getId(), hall.getName(), hall.getCity(), hall.getStatus().name(),
                    hall.getVendor().getVendorId(), hall.getVendor().displayName(), seats, hallBookings.size(),
                    hallBookings.stream().filter(b -> b.getStatus() == BookingStatus.CONFIRMED
                            || b.getStatus() == BookingStatus.COMPLETED).count(),
                    hallBookings.stream().filter(b -> b.getStatus() == BookingStatus.CANCELLED).count(),
                    occupied, occupancy, netByHall.getOrDefault(hall.getId(), BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP),
                    commissionPolicy.effectivePercent(hall)));
        }
        rows.sort(Comparator.comparing(HallPerformance::netRevenue).reversed()
                .thenComparing(HallPerformance::bookings, Comparator.reverseOrder()));
        return new HallReport(range.from, range.to, rows, clock.instant());
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────────

    private record Range(LocalDate from, LocalDate to, Instant start, Instant endExclusive) {
    }

    private Range range(LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock.withZone(zone()));
        LocalDate f = from != null ? from : today;
        LocalDate t = to != null ? to : f;
        if (t.isBefore(f)) {
            throw new BusinessRuleException("INVALID_DATE_RANGE", "'to' must not be before 'from'");
        }
        if (ChronoUnit.DAYS.between(f, t) >= MAX_DAYS) {
            throw new BusinessRuleException("INVALID_DATE_RANGE", "The range can be at most " + MAX_DAYS + " days");
        }
        return new Range(f, t, f.atStartOfDay(zone()).toInstant(), t.plusDays(1).atStartOfDay(zone()).toInstant());
    }

    private List<PaymentTransaction> transactions(Range range) {
        return entityManager.createQuery("""
                        select t from PaymentTransaction t
                        where t.occurredAt >= :start and t.occurredAt < :end""", PaymentTransaction.class)
                .setParameter("start", range.start).setParameter("end", range.endExclusive).getResultList();
    }

    private List<Booking> bookingsCreated(Range range) {
        return entityManager.createQuery("""
                        select b from Booking b join fetch b.studyHall h
                        where b.createdAt >= :start and b.createdAt < :end""", Booking.class)
                .setParameter("start", range.start).setParameter("end", range.endExclusive).getResultList();
    }

    private Map<Long, Booking> bookingsById(Set<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return entityManager.createQuery("""
                        select b from Booking b join fetch b.studyHall h join fetch h.vendor
                        where b.id in :ids""", Booking.class)
                .setParameter("ids", ids).getResultList().stream()
                .collect(Collectors.toMap(Booking::getId, Function.identity()));
    }

    private ZoneId zone() {
        return bookingProperties.zone();
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static final class Acc {
        long payments;
        BigDecimal collected = BigDecimal.ZERO, refunded = BigDecimal.ZERO, commission = BigDecimal.ZERO,
                fees = BigDecimal.ZERO, taxes = BigDecimal.ZERO;

        void add(Acc o) {
            payments += o.payments;
            collected = collected.add(o.collected);
            refunded = refunded.add(o.refunded);
            commission = commission.add(o.commission);
            fees = fees.add(o.fees);
            taxes = taxes.add(o.taxes);
        }

        RevenueDay toDay(LocalDate date) {
            BigDecimal earnings = commission.add(fees).add(taxes);
            return new RevenueDay(date, payments, s(collected), s(refunded), s(collected.subtract(refunded)),
                    s(commission), s(fees), s(taxes), s(earnings));
        }

        private static BigDecimal s(BigDecimal v) {
            return v.setScale(2, RoundingMode.HALF_UP);
        }
    }
}
