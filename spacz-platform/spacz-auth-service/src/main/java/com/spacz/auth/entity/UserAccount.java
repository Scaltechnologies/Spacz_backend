package com.spacz.auth.entity;

import com.spacz.auth.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Duration;
import java.time.Instant;

/**
 * An identity on the platform: login identifiers (email and/or phone), credentials and status only.
 * Profiles live in user-service (students) and studyhall-service (vendors). Phone-OTP accounts
 * have no password until the user sets one.
 */
@Entity
@Table(name = "user_accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Setter
    @Column(unique = true, length = 254)
    private String email;

    /** E.164, e.g. +919876543210. */
    @Setter
    @Column(unique = true, length = 20)
    private String phone;

    @Setter
    @Column(name = "password_hash", length = 100)
    private String passwordHash;

    /** BCrypt hash of the 4-digit login PIN (students and vendors); null when no PIN is set. */
    @Setter
    @Column(name = "pin_hash", length = 100)
    private String pinHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role;

    /** The owning vendor account of an INCHARGE (null for every other role). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_account_id", updatable = false)
    private UserAccount owner;

    @Setter
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AccountStatus status;

    @Column(name = "failed_login_attempts", nullable = false)
    private int failedLoginAttempts;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    /** Legacy {@code user_login.login_id}, set by the MySQL migration. */
    @Setter
    @Column(name = "legacy_login_id", unique = true)
    private Long legacyLoginId;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    /** An incharge (staff) login of a vendor, signing in with a PIN. */
    public static UserAccount createIncharge(UserAccount owner, String email, String phone, String pinHash) {
        if (owner == null || owner.getRole() != Role.VENDOR) {
            throw new IllegalArgumentException("An incharge belongs to a vendor account");
        }
        UserAccount account = create(email, phone, null, Role.INCHARGE);
        account.owner = owner;
        account.pinHash = pinHash;
        return account;
    }

    public Long getOwnerId() {
        return owner == null ? null : owner.getId();
    }

    /** Clears a lockout, e.g. when the owner resets the PIN. */
    public void clearFailedLogins() {
        this.failedLoginAttempts = 0;
        this.lockedUntil = null;
    }

    public static UserAccount create(String email, String phone, String passwordHash, Role role) {
        if (email == null && phone == null) {
            throw new IllegalArgumentException("An account needs an email or a phone number");
        }
        UserAccount account = new UserAccount();
        account.email = email;
        account.phone = phone;
        account.passwordHash = passwordHash;
        account.role = role;
        account.status = AccountStatus.ACTIVE;
        return account;
    }

    public boolean hasPassword() {
        return passwordHash != null;
    }

    public boolean hasPin() {
        return pinHash != null;
    }

    public boolean isLocked(Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    public boolean isActive() {
        return status == AccountStatus.ACTIVE;
    }

    public void registerFailedLogin(int maxAttempts, Duration lockDuration, Instant now) {
        failedLoginAttempts++;
        if (failedLoginAttempts >= maxAttempts) {
            lockedUntil = now.plus(lockDuration);
            failedLoginAttempts = 0;
        }
    }

    public void registerSuccessfulLogin(Instant now) {
        failedLoginAttempts = 0;
        lockedUntil = null;
        lastLoginAt = now;
    }
}
