package com.spacz.auth.service.impl;

import com.spacz.auth.audit.AuditEvents;
import com.spacz.auth.config.OtpProperties;
import com.spacz.auth.dto.AuthResponse;
import com.spacz.auth.dto.ForgotPinRequest;
import com.spacz.auth.entity.UserAccount;
import com.spacz.auth.exception.ForbiddenException;
import com.spacz.auth.exception.SpaczException;
import com.spacz.auth.repository.RefreshTokenRepository;
import com.spacz.auth.repository.UserAccountRepository;
import com.spacz.auth.security.Role;
import com.spacz.auth.service.TokenService;
import com.spacz.auth.service.firebase.FirebaseTokenVerifier;
import com.spacz.auth.service.support.PhoneNumbers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Clock;

/**
 * Forgot PIN for students and partners: the app verifies the account's phone number with a Firebase
 * Phone Auth OTP, then sends the Firebase ID token with the new PIN. Owning the phone is the proof, so
 * the old PIN is not needed. A reset clears a lockout, signs out every other session and logs the user in.
 *
 * <p>Incharge PINs are reset by the hall owner, and admins sign in with a password, so neither can use this.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PinResetService {

    private final FirebaseTokenVerifier firebaseTokenVerifier;
    private final UserAccountRepository accountRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final OtpProperties otpProperties;
    private final AuditEvents auditEvents;
    private final Clock clock;

    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public AuthResponse resetForgottenPin(ForgotPinRequest request) {
        String phone = PhoneNumbers.normalize(firebaseTokenVerifier.verifyPhone(request.idToken()),
                otpProperties.defaultCountryCode());
        UserAccount account = accountRepository.findByPhone(phone)
                .filter(a -> request.accountType() == null || a.getRole() == request.accountType())
                .orElseThrow(() -> new SpaczException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                        "No " + accountLabel(request.accountType()) + " uses this phone number. Sign up instead."));
        if (account.getRole() == Role.ADMIN) {
            throw new ForbiddenException("PIN_RESET_NOT_ALLOWED", "Admin accounts sign in with a password");
        }
        if (account.getRole() == Role.INCHARGE) {
            throw new ForbiddenException("PIN_RESET_BY_OWNER", "Ask the study hall owner to reset your PIN");
        }
        AuthServiceImpl.ensureActive(account);

        Instant now = clock.instant();
        account.setPinHash(passwordEncoder.encode(request.newPin()));
        account.clearFailedLogins();
        int revoked = refreshTokenRepository.revokeAllActive(account.getId(), now);
        account.registerSuccessfulLogin(now);
        auditEvents.record(account.getId(), account.getRole().name(), "PIN_RESET", "ACCOUNT", account.getId(),
                "PIN reset after phone verification (Firebase OTP)");
        log.info("PIN reset for {} account {} via Firebase OTP ({} other session(s) signed out)",
                account.getRole(), account.getId(), revoked);
        return tokenService.issueTokens(account);
    }

    private static String accountLabel(Role accountType) {
        if (accountType == Role.VENDOR) {
            return "partner account";
        }
        if (accountType == Role.USER) {
            return "student account";
        }
        return "SPACZ account";
    }
}
