package com.spacz.auth.service.impl;

import com.spacz.auth.audit.AuditEvents;
import com.spacz.auth.dto.AccountResponse;
import com.spacz.auth.entity.AccountStatus;
import com.spacz.auth.entity.UserAccount;
import com.spacz.auth.exception.BusinessRuleException;
import com.spacz.auth.exception.DuplicateResourceException;
import com.spacz.auth.exception.ResourceNotFoundException;
import com.spacz.auth.mapper.AccountMapper;
import com.spacz.auth.repository.RefreshTokenRepository;
import com.spacz.auth.repository.UserAccountRepository;
import com.spacz.auth.security.Role;
import com.spacz.auth.service.support.PhoneNumbers;
import com.spacz.auth.config.OtpProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Locale;
import java.util.Objects;

/**
 * Incharge (staff) logins of a vendor. Only studyhall-service calls this (internal API key), on behalf of the
 * owner it authenticated; every operation re-checks that the incharge belongs to that owner. PINs are stored
 * as BCrypt hashes only. Deactivating, resetting the PIN or revoking access signs the incharge out everywhere.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InchargeAccountService {

    private final UserAccountRepository accountRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccountMapper accountMapper;
    private final OtpProperties otpProperties;
    private final AuditEvents auditEvents;
    private final Clock clock;

    @Transactional
    public AccountResponse create(Long ownerId, String rawEmail, String rawPhone, String pin) {
        UserAccount owner = accountRepository.findById(ownerId)
                .filter(a -> a.getRole() == Role.VENDOR)
                .orElseThrow(() -> new ResourceNotFoundException("Vendor account", ownerId));
        String email = normalizeEmail(rawEmail);
        String phone = PhoneNumbers.normalize(rawPhone, otpProperties.defaultCountryCode());
        if (email == null && phone == null) {
            throw new BusinessRuleException("IDENTIFIER_REQUIRED", "Give the incharge an email address or a phone number");
        }
        ensureFree(email, phone, null);
        UserAccount account = accountRepository.saveAndFlush(
                UserAccount.createIncharge(owner, email, phone, passwordEncoder.encode(pin)));
        auditEvents.record(ownerId, Role.VENDOR.name(), "INCHARGE_CREATED", "ACCOUNT", account.getId(), "Incharge login created");
        log.info("Incharge account {} created by vendor {}", account.getId(), ownerId);
        return accountMapper.toResponse(account);
    }

    @Transactional
    public AccountResponse updateContact(Long ownerId, Long inchargeId, String rawEmail, String rawPhone) {
        UserAccount account = owned(ownerId, inchargeId);
        String email = normalizeEmail(rawEmail);
        String phone = PhoneNumbers.normalize(rawPhone, otpProperties.defaultCountryCode());
        if (email == null && phone == null) {
            throw new BusinessRuleException("IDENTIFIER_REQUIRED", "Give the incharge an email address or a phone number");
        }
        ensureFree(email, phone, account.getId());
        account.setEmail(email);
        account.setPhone(phone);
        auditEvents.record(ownerId, Role.VENDOR.name(), "INCHARGE_UPDATED", "ACCOUNT", inchargeId, "Incharge login details changed");
        return accountMapper.toResponse(accountRepository.saveAndFlush(account));
    }

    @Transactional
    public AccountResponse resetPin(Long ownerId, Long inchargeId, String pin) {
        UserAccount account = owned(ownerId, inchargeId);
        account.setPinHash(passwordEncoder.encode(pin));
        account.clearFailedLogins();
        refreshTokenRepository.revokeAllActive(inchargeId, clock.instant());
        auditEvents.record(ownerId, Role.VENDOR.name(), "INCHARGE_PIN_RESET", "ACCOUNT", inchargeId, "Incharge PIN reset by owner");
        return accountMapper.toResponse(account);
    }

    /**
     * ACTIVE / SUSPENDED (deactivated, can be re-activated) / DISABLED (access revoked for good: the email and phone
     * number are released so they can be used for a new login).
     */
    @Transactional
    public AccountResponse setStatus(Long ownerId, Long inchargeId, AccountStatus status) {
        UserAccount account = owned(ownerId, inchargeId);
        if (account.getStatus() == AccountStatus.DISABLED) {
            throw new BusinessRuleException("INCHARGE_REVOKED", "This incharge's access was revoked; create a new incharge instead");
        }
        account.setStatus(status);
        if (status != AccountStatus.ACTIVE) {
            refreshTokenRepository.revokeAllActive(inchargeId, clock.instant());
        }
        if (status == AccountStatus.DISABLED) {
            account.setEmail("revoked-incharge-" + inchargeId + "@deleted.spacz.invalid");
            account.setPhone(null);
            account.setPinHash(null);
        }
        auditEvents.record(ownerId, Role.VENDOR.name(), "INCHARGE_STATUS_" + status, "ACCOUNT", inchargeId,
                "Incharge status set to " + status);
        return accountMapper.toResponse(accountRepository.saveAndFlush(account));
    }

    private UserAccount owned(Long ownerId, Long inchargeId) {
        return accountRepository.findById(inchargeId)
                .filter(a -> a.getRole() == Role.INCHARGE && Objects.equals(a.getOwnerId(), ownerId))
                .orElseThrow(() -> new ResourceNotFoundException("Incharge", inchargeId));
    }

    private void ensureFree(String email, String phone, Long selfId) {
        if (email != null && accountRepository.findByEmail(email).filter(a -> !a.getId().equals(selfId)).isPresent()) {
            throw new DuplicateResourceException("An account with this email already exists");
        }
        if (phone != null && accountRepository.findByPhone(phone).filter(a -> !a.getId().equals(selfId)).isPresent()) {
            throw new DuplicateResourceException("An account with this phone number already exists");
        }
    }

    private static String normalizeEmail(String email) {
        return email == null || email.isBlank() ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}
