package com.spacz.studyhall.service.support;

import com.spacz.studyhall.config.WalletProperties;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.entity.VendorProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The commission SPACZ takes on a booking's seat revenue (seat price - discount): the hall's configured
 * percentage, else its vendor's, else the platform default (spacz.wallet.commission-percent).
 */
@Component
@RequiredArgsConstructor
public class CommissionPolicy {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final WalletProperties properties;

    public BigDecimal platformDefault() {
        return properties.commissionPercent();
    }

    public BigDecimal effectivePercent(VendorProfile vendor) {
        return vendor != null && vendor.getCommissionPercent() != null ? vendor.getCommissionPercent() : platformDefault();
    }

    public BigDecimal effectivePercent(StudyHall hall) {
        if (hall == null) return platformDefault();
        return hall.getCommissionPercent() != null ? hall.getCommissionPercent() : effectivePercent(hall.getVendor());
    }

    public BigDecimal commission(BigDecimal seatRevenue, StudyHall hall) {
        return seatRevenue.multiply(effectivePercent(hall)).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }
}
