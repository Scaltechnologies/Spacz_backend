package com.spacz.auth.service.impl;

import com.spacz.auth.audit.AuditEvents;
import com.spacz.auth.client.StudyHallServiceClient;
import com.spacz.auth.client.UserServiceClient;
import com.spacz.auth.client.dto.CreateUserProfileRequest;
import com.spacz.auth.client.dto.CreateVendorProfileRequest;
import com.spacz.auth.dto.PinLoginRequest;
import com.spacz.auth.dto.PinRegisterRequest;
import com.spacz.auth.dto.SetPinRequest;
import com.spacz.auth.exception.BusinessRuleException;
import com.spacz.auth.config.AuthProperties;
import com.spacz.auth.config.OtpProperties;
import com.spacz.auth.dto.AuthResponse;
import com.spacz.auth.dto.LoginRequest;
import com.spacz.auth.dto.RegisterUserRequest;
import com.spacz.auth.entity.AccountStatus;
import com.spacz.auth.entity.RefreshToken;
import com.spacz.auth.entity.UserAccount;
import com.spacz.auth.exception.DuplicateResourceException;
import com.spacz.auth.exception.ForbiddenException;
import com.spacz.auth.exception.ServiceUnavailableException;
import com.spacz.auth.mapper.AccountMapper;
import com.spacz.auth.repository.RefreshTokenRepository;
import com.spacz.auth.repository.UserAccountRepository;
import com.spacz.auth.security.Role;
import com.spacz.auth.service.TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-09-25T10:00:00Z");

    @Mock
    private UserAccountRepository accountRepository;
    @Mock
    private RefreshTokenRepository refreshTokenRepository;
    @Mock
    private TokenService tokenService;
    @Mock
    private UserServiceClient userServiceClient;
    @Mock
    private StudyHallServiceClient studyHallServiceClient;
    @Mock
    private AuditEvents auditEvents;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);
    private AuthServiceImpl authService;

    @BeforeEach
    void setUp() {
        AuthProperties properties = new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7), 3,
                Duration.ofMinutes(15), new AuthProperties.BootstrapAdmin(null, null));
        authService = new AuthServiceImpl(accountRepository, refreshTokenRepository, passwordEncoder, tokenService,
                userServiceClient, studyHallServiceClient, new AccountMapper(), properties,
                new OtpProperties(6, Duration.ofMinutes(5), 5, Duration.ofSeconds(30), 5, "+91", "log", false),
                auditEvents, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void registerUserCreatesAccountThenProfileAndIssuesTokens() {
        when(accountRepository.existsByEmail("asha@example.com")).thenReturn(false);
        when(accountRepository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> withId(inv.getArgument(0), 42L));
        AuthResponse issued = new AuthResponse("access", "refresh", "Bearer", 900, null);
        when(tokenService.issueTokens(any())).thenReturn(issued);

        AuthResponse response = authService.registerUser(new RegisterUserRequest(
                "  Asha@Example.com ", "Secret123", "Asha", "Rao", "+919876543210", "Hyderabad"));

        assertThat(response).isSameAs(issued);
        ArgumentCaptor<UserAccount> saved = ArgumentCaptor.forClass(UserAccount.class);
        verify(accountRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("asha@example.com");
        assertThat(saved.getValue().getRole()).isEqualTo(Role.USER);
        assertThat(passwordEncoder.matches("Secret123", saved.getValue().getPasswordHash())).isTrue();

        ArgumentCaptor<CreateUserProfileRequest> profile = ArgumentCaptor.forClass(CreateUserProfileRequest.class);
        verify(userServiceClient).createProfile(profile.capture());
        assertThat(profile.getValue().userId()).isEqualTo(42L);
        assertThat(profile.getValue().firstName()).isEqualTo("Asha");
    }

    @Test
    void registerWithExistingEmailIsRejected() {
        when(accountRepository.existsByEmail("asha@example.com")).thenReturn(true);

        assertThatThrownBy(() -> authService.registerUser(new RegisterUserRequest(
                "asha@example.com", "Secret123", "Asha", null, null, null)))
                .isInstanceOf(DuplicateResourceException.class);
        verify(userServiceClient, never()).createProfile(any());
    }

    @Test
    void registrationFailsWhenProfileServiceIsDownSoTheTransactionRollsBack() {
        when(accountRepository.existsByEmail(anyString())).thenReturn(false);
        when(accountRepository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> withId(inv.getArgument(0), 7L));
        doThrow(new ServiceUnavailableException("user-service", "down")).when(userServiceClient).createProfile(any());

        assertThatThrownBy(() -> authService.registerUser(new RegisterUserRequest(
                "x@example.com", "Secret123", "X", null, null, null)))
                .isInstanceOf(ServiceUnavailableException.class);
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    void loginWithCorrectPasswordSucceeds() {
        UserAccount account = account("asha@example.com", "Secret123", AccountStatus.ACTIVE);
        when(accountRepository.findByEmail("asha@example.com")).thenReturn(Optional.of(account));
        when(tokenService.issueTokens(account)).thenReturn(new AuthResponse("a", "r", "Bearer", 900, null));

        authService.login(new LoginRequest("ASHA@example.com", "Secret123"));

        assertThat(account.getLastLoginAt()).isEqualTo(NOW);
        assertThat(account.getFailedLoginAttempts()).isZero();
    }

    @Test
    void wrongPasswordIsRejectedAndLocksAfterMaxAttempts() {
        UserAccount account = account("asha@example.com", "Secret123", AccountStatus.ACTIVE);
        when(accountRepository.findByEmail("asha@example.com")).thenReturn(Optional.of(account));
        LoginRequest wrong = new LoginRequest("asha@example.com", "Wrong1234");

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> authService.login(wrong)).isInstanceOf(InvalidCredentialsException.class);
        }
        assertThat(account.isLocked(NOW)).isTrue();
        // Even the right password is refused while locked.
        assertThatThrownBy(() -> authService.login(new LoginRequest("asha@example.com", "Secret123")))
                .isInstanceOf(ForbiddenException.class)
                .extracting("errorCode").isEqualTo("ACCOUNT_LOCKED");
    }

    @Test
    void unknownEmailGetsTheSameGenericError() {
        when(accountRepository.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(new LoginRequest("nobody@example.com", "Secret123")))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid email or password");
    }

    @Test
    void suspendedAccountCannotLogIn() {
        UserAccount account = account("v@example.com", "Secret123", AccountStatus.SUSPENDED);
        when(accountRepository.findByEmail("v@example.com")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> authService.login(new LoginRequest("v@example.com", "Secret123")))
                .isInstanceOf(ForbiddenException.class)
                .extracting("errorCode").isEqualTo("ACCOUNT_SUSPENDED");
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    void reusingARevokedRefreshTokenRevokesAllSessions() {
        UserAccount account = withId(account("asha@example.com", "Secret123", AccountStatus.ACTIVE), 5L);
        RefreshToken token = RefreshToken.issue(account, "hash", NOW.plus(Duration.ofDays(1)));
        token.revoke(NOW.minusSeconds(60));
        when(tokenService.hash("raw")).thenReturn("hash");
        when(refreshTokenRepository.findByTokenHashForUpdate("hash")).thenReturn(Optional.of(token));

        assertThatThrownBy(() -> authService.refresh("raw")).isInstanceOf(InvalidCredentialsException.class);
        verify(refreshTokenRepository).revokeAllActive(eq(5L), any());
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    void refreshRotatesTheToken() {
        UserAccount account = withId(account("asha@example.com", "Secret123", AccountStatus.ACTIVE), 5L);
        RefreshToken token = RefreshToken.issue(account, "hash", NOW.plus(Duration.ofDays(1)));
        when(tokenService.hash("raw")).thenReturn("hash");
        when(refreshTokenRepository.findByTokenHashForUpdate("hash")).thenReturn(Optional.of(token));
        when(tokenService.issueTokens(account)).thenReturn(new AuthResponse("a2", "r2", "Bearer", 900, null));

        AuthResponse response = authService.refresh("raw");

        assertThat(response.refreshToken()).isEqualTo("r2");
        assertThat(token.isRevoked()).isTrue();
    }

    @Test
    void deletingOwnAccountErasesProfileReleasesIdentifiersAndRevokesSessions() {
        UserAccount account = withId(UserAccount.create(null, "+919000000001", null, Role.USER), 9L);
        account.setStatus(AccountStatus.ACTIVE);
        when(accountRepository.findById(9L)).thenReturn(Optional.of(account));

        authService.deleteOwnAccount(9L);

        verify(userServiceClient).eraseProfile(9L);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.DISABLED);
        assertThat(account.getPhone()).isNull();
        assertThat(account.getEmail()).isEqualTo("deleted-9@deleted.spacz.invalid");
        assertThat(account.hasPassword()).isFalse();
        verify(accountRepository).saveAndFlush(account);
        verify(refreshTokenRepository).revokeAllActive(eq(9L), any());
    }

    @Test
    void vendorsCannotDeleteTheirAccountFromTheApp() {
        UserAccount vendor = withId(UserAccount.create("v@example.com", null, null, Role.VENDOR), 3L);
        vendor.setStatus(AccountStatus.ACTIVE);
        when(accountRepository.findById(3L)).thenReturn(Optional.of(vendor));

        assertThatThrownBy(() -> authService.deleteOwnAccount(3L))
                .isInstanceOf(ForbiddenException.class)
                .extracting("errorCode").isEqualTo("ACCOUNT_DELETION_NOT_SUPPORTED");
        verify(userServiceClient, never()).eraseProfile(any());
        assertThat(vendor.getStatus()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void accountStaysActiveWhenProfileErasureFails() {
        UserAccount account = withId(account("asha@example.com", "Secret123", AccountStatus.ACTIVE), 5L);
        when(accountRepository.findById(5L)).thenReturn(Optional.of(account));
        org.mockito.Mockito.doThrow(new ServiceUnavailableException("user-service", "down"))
                .when(userServiceClient).eraseProfile(5L);

        assertThatThrownBy(() -> authService.deleteOwnAccount(5L)).isInstanceOf(ServiceUnavailableException.class);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getEmail()).isEqualTo("asha@example.com");
        verify(refreshTokenRepository, never()).revokeAllActive(any(), any());
    }

    @Test
    void deletingAnAlreadyDeletedAccountIsANoOp() {
        UserAccount account = withId(account("deleted-5@deleted.spacz.invalid", "x", AccountStatus.DISABLED), 5L);
        when(accountRepository.findById(5L)).thenReturn(Optional.of(account));

        authService.deleteOwnAccount(5L);

        verify(userServiceClient, never()).eraseProfile(any());
    }

    @Test
    void pinRegistrationHashesThePinAndCreatesAStudentProfile() {
        when(accountRepository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> withId(inv.getArgument(0), 21L));
        when(tokenService.issueTokens(any())).thenReturn(new AuthResponse("a", "r", "Bearer", 900, null));

        authService.registerWithPin(new PinRegisterRequest(Role.USER, "Asha Rao", null, "9876543210", "4821"));

        ArgumentCaptor<UserAccount> saved = ArgumentCaptor.forClass(UserAccount.class);
        verify(accountRepository).saveAndFlush(saved.capture());
        UserAccount account = saved.getValue();
        assertThat(account.getRole()).isEqualTo(Role.USER);
        assertThat(account.getPhone()).isEqualTo("+919876543210");
        assertThat(account.hasPassword()).isFalse();
        assertThat(account.getPinHash()).isNotEqualTo("4821").startsWith("$2");
        assertThat(passwordEncoder.matches("4821", account.getPinHash())).isTrue();
        ArgumentCaptor<CreateUserProfileRequest> profile = ArgumentCaptor.forClass(CreateUserProfileRequest.class);
        verify(userServiceClient).createProfile(profile.capture());
        assertThat(profile.getValue().firstName()).isEqualTo("Asha");
        assertThat(profile.getValue().lastName()).isEqualTo("Rao");
    }

    @Test
    void pinRegistrationOfAVendorCreatesAVendorProfile() {
        when(accountRepository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> withId(inv.getArgument(0), 22L));

        authService.registerWithPin(new PinRegisterRequest(Role.VENDOR, "Ravi Kumar", "Ravi@Hall.in", null, "1234"));

        ArgumentCaptor<CreateVendorProfileRequest> vendor = ArgumentCaptor.forClass(CreateVendorProfileRequest.class);
        verify(studyHallServiceClient).createVendorProfile(vendor.capture());
        assertThat(vendor.getValue().contactName()).isEqualTo("Ravi Kumar");
        assertThat(vendor.getValue().email()).isEqualTo("ravi@hall.in");
        verify(userServiceClient, never()).createProfile(any());
    }

    @Test
    void pinRegistrationRejectsAdminAndDuplicateIdentifiers() {
        assertThatThrownBy(() -> authService.registerWithPin(new PinRegisterRequest(Role.ADMIN, "X", "x@y.in", null, "1234")))
                .isInstanceOf(ForbiddenException.class);
        when(accountRepository.existsByPhone("+919876543210")).thenReturn(true);
        assertThatThrownBy(() -> authService.registerWithPin(new PinRegisterRequest(Role.USER, "X", null, "9876543210", "1234")))
                .isInstanceOf(DuplicateResourceException.class);
        verify(accountRepository, never()).saveAndFlush(any());
    }

    @Test
    void pinLoginWorksWithEmailOrPhoneAndReturnsTheAccount() {
        UserAccount vendor = withId(UserAccount.create("v@hall.in", "+919000000009", null, Role.VENDOR), 30L);
        vendor.setStatus(AccountStatus.ACTIVE);
        vendor.setPinHash(passwordEncoder.encode("2468"));
        when(accountRepository.findByPhone("+919000000009")).thenReturn(Optional.of(vendor));
        when(accountRepository.findByEmail("v@hall.in")).thenReturn(Optional.of(vendor));
        when(tokenService.issueTokens(vendor)).thenReturn(new AuthResponse("a", "r", "Bearer", 900, null));

        assertThat(authService.loginWithPin(new PinLoginRequest("9000000009", "2468")).accessToken()).isEqualTo("a");
        assertThat(authService.loginWithPin(new PinLoginRequest("V@Hall.in", "2468")).accessToken()).isEqualTo("a");
    }

    @Test
    void wrongPinsLockTheAccount() {
        UserAccount account = withId(UserAccount.create("s@x.in", null, null, Role.USER), 31L);
        account.setStatus(AccountStatus.ACTIVE);
        account.setPinHash(passwordEncoder.encode("1357"));
        when(accountRepository.findByEmail("s@x.in")).thenReturn(Optional.of(account));

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> authService.loginWithPin(new PinLoginRequest("s@x.in", "0000")))
                    .isInstanceOf(InvalidCredentialsException.class);
        }
        assertThatThrownBy(() -> authService.loginWithPin(new PinLoginRequest("s@x.in", "1357")))
                .isInstanceOf(ForbiddenException.class)
                .extracting("errorCode").isEqualTo("ACCOUNT_LOCKED");
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    void adminAccountsCannotUsePinLogin() {
        UserAccount admin = withId(UserAccount.create("admin@spacz.in", null, "x", Role.ADMIN), 1L);
        admin.setStatus(AccountStatus.ACTIVE);
        admin.setPinHash(passwordEncoder.encode("1111"));
        when(accountRepository.findByEmail("admin@spacz.in")).thenReturn(Optional.of(admin));

        assertThatThrownBy(() -> authService.loginWithPin(new PinLoginRequest("admin@spacz.in", "1111")))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    void changingAPinNeedsTheCurrentOne() {
        UserAccount account = withId(UserAccount.create("s@x.in", null, null, Role.USER), 32L);
        account.setPinHash(passwordEncoder.encode("1357"));
        when(accountRepository.findById(32L)).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> authService.setPin(32L, new SetPinRequest("9999", "2468")))
                .isInstanceOf(BusinessRuleException.class);
        authService.setPin(32L, new SetPinRequest("1357", "2468"));
        assertThat(passwordEncoder.matches("2468", account.getPinHash())).isTrue();
    }

    private UserAccount account(String email, String password, AccountStatus status) {
        UserAccount account = UserAccount.create(email, null, passwordEncoder.encode(password), Role.USER);
        account.setStatus(status);
        return account;
    }

    private static UserAccount withId(UserAccount account, Long id) {
        ReflectionTestUtils.setField(account, "id", id);
        return account;
    }
}
