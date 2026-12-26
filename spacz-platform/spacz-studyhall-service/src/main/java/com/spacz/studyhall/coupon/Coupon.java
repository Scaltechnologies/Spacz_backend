package com.spacz.studyhall.coupon;

import com.spacz.studyhall.entity.BookingPlan;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/** A discount code a student enters at checkout. Managed by admins; the discount is always computed here. */
@Entity
@Table(name = "coupons")
@Getter @Setter @NoArgsConstructor
public class Coupon {

    public enum DiscountType { PERCENTAGE, FIXED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Setter(lombok.AccessLevel.NONE)
    private Long id;

    /** Stored upper-case; students may type it in any case. */
    @Column(nullable = false, unique = true, length = 30)
    private String code;

    @Column(nullable = false, length = 120)
    private String title;

    @Column(length = 1000)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "discount_type", nullable = false, length = 20)
    private DiscountType discountType;

    @Column(name = "discount_value", nullable = false, precision = 10, scale = 2)
    private BigDecimal discountValue;

    /** Cap of a PERCENTAGE discount (null = none). */
    @Column(name = "max_discount", precision = 10, scale = 2)
    private BigDecimal maxDiscount;

    /** Compared with the seat price before any discount. */
    @Column(name = "min_booking_amount", precision = 12, scale = 2)
    private BigDecimal minBookingAmount;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** null = unlimited */
    @Column(name = "total_usage_limit")
    private Integer totalUsageLimit;

    /** null = unlimited */
    @Column(name = "per_user_limit")
    private Integer perUserLimit;

    /** null = daily and monthly bookings */
    @Enumerated(EnumType.STRING)
    @Column(name = "applicable_plan", length = 10)
    private BookingPlan applicablePlan;

    @Column(name = "all_halls", nullable = false)
    private boolean allHalls = true;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "coupon_halls", joinColumns = @JoinColumn(name = "coupon_id"))
    @Column(name = "study_hall_id", nullable = false)
    private Set<Long> hallIds = new LinkedHashSet<>();

    @Column(nullable = false)
    private boolean active = true;

    @Column(nullable = false)
    private boolean archived;

    @Column(name = "created_by", updatable = false)
    private Long createdBy;

    @Column(name = "updated_by")
    private Long updatedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    public boolean appliesToHall(Long studyHallId) {
        return allHalls || hallIds.contains(studyHallId);
    }

    public boolean appliesToPlan(BookingPlan plan) {
        return applicablePlan == null || applicablePlan == plan;
    }

    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    public boolean isStarted(Instant now) {
        return !now.isBefore(startsAt);
    }
}
