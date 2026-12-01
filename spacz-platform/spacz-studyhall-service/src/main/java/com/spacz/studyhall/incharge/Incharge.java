package com.spacz.studyhall.incharge;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Study hall staff created by a vendor (the owner). The login itself (email/phone + PIN) lives in auth-service
 * (accountId); this row holds who the incharge is, whose staff it is and where it may work.
 */
@Entity
@Table(name = "incharges")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Incharge {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** auth-service account id of the incharge login. */
    @Column(name = "account_id", nullable = false, unique = true, updatable = false)
    private Long accountId;

    /** The owner's vendor id (its auth account id). */
    @Column(name = "vendor_id", nullable = false, updatable = false)
    private Long vendorId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(length = 254)
    private String email;

    @Column(length = 20)
    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InchargeStatus status;

    @OneToMany(mappedBy = "incharge", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<InchargeAssignment> assignments = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    public static Incharge of(Long vendorId, Long accountId, String name, String email, String phone) {
        Incharge incharge = new Incharge();
        incharge.vendorId = vendorId;
        incharge.accountId = accountId;
        incharge.name = name;
        incharge.email = email;
        incharge.phone = phone;
        incharge.status = InchargeStatus.ACTIVE;
        return incharge;
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
