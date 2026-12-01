package com.spacz.admin.entity;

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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/** A banner in the student app. Admin banners are APPROVED at once; vendor banners need admin approval. */
@Entity
@Table(name = "banners")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Banner {

    public enum Audience { ALL_USERS, STUDY_HALLS }

    public enum Status { PENDING, APPROVED, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 120)
    private String title;

    @Column(length = 500)
    private String description;

    @Column(name = "image_url", nullable = false, length = 500)
    private String imageUrl;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Audience audience = Audience.ALL_USERS;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "banner_study_halls", joinColumns = @JoinColumn(name = "banner_id"))
    @Column(name = "study_hall_id", nullable = false)
    private Set<Long> studyHallIds = new LinkedHashSet<>();

    @Column(name = "start_at", nullable = false)
    private Instant startAt;

    @Column(name = "end_at", nullable = false)
    private Instant endAt;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.APPROVED;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "submitted_by_vendor_id", updatable = false)
    private Long submittedByVendorId;

    @Column(name = "created_by", updatable = false)
    private Long createdBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    public static Banner byAdmin(Long adminId) {
        Banner banner = new Banner();
        banner.createdBy = adminId;
        banner.status = Status.APPROVED;
        return banner;
    }

    public static Banner byVendor(Long vendorId) {
        Banner banner = new Banner();
        banner.createdBy = vendorId;
        banner.submittedByVendorId = vendorId;
        banner.status = Status.PENDING;
        banner.audience = Audience.STUDY_HALLS;
        return banner;
    }

    public boolean isLive(Instant now) {
        return active && status == Status.APPROVED && !now.isBefore(startAt) && now.isBefore(endAt);
    }
}
