package com.spacz.studyhall.wallet.service;

import com.spacz.studyhall.config.BookingProperties;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.repository.BookingRepository;
import com.spacz.studyhall.repository.StudyHallRepository;
import com.spacz.studyhall.service.support.CommissionPolicy;
import com.spacz.studyhall.wallet.entity.WalletEntryType;
import com.spacz.studyhall.wallet.repository.WalletEntryRepository;
import com.spacz.studyhall.wallet.repository.WithdrawalRepository;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A partner's money for a period, line by line: what students paid, what SPACZ keeps, and what reaches the partner.
 * <p>
 * Only charges that the platform actually applies today are deducted. The commission is the configured rate
 * (hall → vendor → platform default, 0% unless an admin sets one). Payment-gateway charges and any other
 * deductions are <b>not</b> deducted from partners: the business model is not approved yet, so they are reported
 * as 0 with status {@code NOT_APPLIED}. The wallet credits and paid withdrawals come straight from the ledger.
 */
@Service
@RequiredArgsConstructor
public class EarningsBreakdownService {

    private static final List<BookingStatus> PAID = List.of(BookingStatus.CONFIRMED, BookingStatus.COMPLETED);
    private static final int MAX_DAYS = 366;

    private final BookingRepository bookings;
    private final StudyHallRepository halls;
    private final WalletEntryRepository walletEntries;
    private final WithdrawalRepository withdrawals;
    private final CommissionPolicy commissionPolicy;
    private final BookingProperties bookingProperties;
    private final Clock clock;

    @Schema(description = "A charge line: amount, and whether it is applied, configured, or awaiting a business decision")
    public record Charge(BigDecimal amount, String status, String note) {
    }

    public record HallRate(Long studyHallId, String studyHallName, BigDecimal commissionPercent,
                           @Schema(description = "HALL / VENDOR / PLATFORM: where the rate comes from") String source) {
    }

    public record Breakdown(
            LocalDate from, LocalDate to, int paidBookings,
            @Schema(description = "Total students paid for these bookings (seat price - discount + platform charges + tax)")
            BigDecimal bookingAmount,
            @Schema(description = "Seat price minus discounts: the partner's revenue before commission") BigDecimal seatRevenue,
            @Schema(description = "Paid by students on top of the seat price; kept by SPACZ, never taken from the partner")
            Charge platformCharges,
            @Schema(description = "Tax on platform charges, paid by students") Charge taxes,
            Charge platformCommission,
            Charge paymentGatewayCharges,
            Charge otherDeductions,
            @Schema(description = "seatRevenue - platformCommission (the only deduction applied)") BigDecimal netPartnerEarnings,
            @Schema(description = "Online earnings credited to the wallet in this period (ledger)") BigDecimal walletCredited,
            @Schema(description = "Withdrawals paid out to the partner in this period (ledger)") BigDecimal paidOut,
            BigDecimal platformDefaultCommissionPercent,
            List<HallRate> commissionRates,
            @Schema(description = "Items that depend on business decisions not yet made") List<String> pendingDecisions) {
    }

    @Transactional(readOnly = true)
    public Breakdown breakdown(Long vendorId, LocalDate from, LocalDate to) {
        ZoneId zone = bookingProperties.zone();
        LocalDate today = LocalDate.now(clock.withZone(zone));
        LocalDate start = from != null ? from : today.withDayOfMonth(1);
        LocalDate end = to != null ? to : today;
        if (end.isBefore(start)) {
            throw new BusinessRuleException("INVALID_RANGE", "'to' must not be before 'from'");
        }
        if (start.plusDays(MAX_DAYS).isBefore(end)) {
            throw new BusinessRuleException("RANGE_TOO_LONG", "Choose a period of at most one year");
        }
        Instant fromInstant = start.atStartOfDay(zone).toInstant();
        Instant toInstant = end.plusDays(1).atStartOfDay(zone).toInstant();

        List<Booking> paid = bookings.findConfirmedForVendor(vendorId, PAID, fromInstant, toInstant);
        BigDecimal seatRevenue = BigDecimal.ZERO;
        BigDecimal platform = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal commission = BigDecimal.ZERO;
        for (Booking b : paid) {
            BigDecimal seat = nz(b.getBaseAmount()).subtract(nz(b.getDiscountAmount()));
            seatRevenue = seatRevenue.add(seat);
            platform = platform.add(nz(b.getPlatformCharges()));
            tax = tax.add(nz(b.getTaxAmount()));
            commission = commission.add(commissionPolicy.commission(seat, b.getStudyHall()));
        }
        BigDecimal bookingAmount = seatRevenue.add(platform).add(tax);

        Map<Long, HallRate> rates = new LinkedHashMap<>();
        halls.findByVendor_VendorId(vendorId, org.springframework.data.domain.PageRequest.of(0, 500)).getContent().stream()
                .sorted(Comparator.comparing(StudyHall::getName, String.CASE_INSENSITIVE_ORDER))
                .forEach(h -> rates.put(h.getId(), new HallRate(h.getId(), h.getName(), commissionPolicy.effectivePercent(h),
                        h.getCommissionPercent() != null ? "HALL"
                                : h.getVendor().getCommissionPercent() != null ? "VENDOR" : "PLATFORM")));
        boolean anyCommission = rates.values().stream().anyMatch(r -> r.commissionPercent().signum() > 0);

        return new Breakdown(start, end, paid.size(), bookingAmount, seatRevenue,
                new Charge(platform, "PAID_BY_STUDENT", "Added to the student's bill; not deducted from you"),
                new Charge(tax, "PAID_BY_STUDENT", "Tax on platform charges, paid by the student"),
                new Charge(commission, anyCommission ? "APPLIED" : "NOT_APPLIED",
                        anyCommission ? "At your configured commission rate" : "No commission is charged at present"),
                new Charge(BigDecimal.ZERO, "NOT_APPLIED", "Not deducted from partners; awaiting business approval"),
                new Charge(BigDecimal.ZERO, "NOT_APPLIED", "No other deductions apply"),
                seatRevenue.subtract(commission),
                walletEntries.sumByTypeBetween(vendorId, WalletEntryType.BOOKING_EARNING, fromInstant, toInstant),
                withdrawals.sumPaidBetween(vendorId, fromInstant, toInstant),
                commissionPolicy.platformDefault(),
                List.copyOf(rates.values()),
                List.of("Commission model and rates", "Payment-gateway charge sharing", "Payout schedule and fees"));
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
