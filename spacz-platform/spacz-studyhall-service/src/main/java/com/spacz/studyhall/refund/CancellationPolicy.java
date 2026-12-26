package com.spacz.studyhall.refund;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** One version of the cancellation and refund rules. Never changed: an admin's edit adds the next version. */
@Entity
@Table(name = "cancellation_policies")
@Getter @NoArgsConstructor @AllArgsConstructor @Builder
public class CancellationPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** May students cancel paid bookings themselves? Unpaid holds can always be given up. */
    @Column(name = "student_cancellation_enabled", nullable = false, updatable = false)
    private boolean studentCancellationEnabled;

    /** Hours before the start date begins until which a paid booking can be cancelled (0 = until the start date). */
    @Column(name = "cancel_min_notice_hours", nullable = false, updatable = false)
    private int cancelMinNoticeHours;

    /** May students ask for refunds? Admins can always start one. */
    @Column(name = "refund_requests_enabled", nullable = false, updatable = false)
    private boolean refundRequestsEnabled;

    /** The booking must have been cancelled at least this many hours before its start date (0 = no such rule). */
    @Column(name = "refund_min_notice_hours", nullable = false, updatable = false)
    private int refundMinNoticeHours;

    /** Days after the cancellation in which a refund can be requested; null = no limit. */
    @Column(name = "refund_request_window_days", updatable = false)
    private Integer refundRequestWindowDays;

    @Column(name = "effective_from", nullable = false, updatable = false)
    private Instant effectiveFrom;

    /** The admin; null for the rules SPACZ started with. */
    @Column(name = "created_by", updatable = false)
    private Long createdBy;
}
