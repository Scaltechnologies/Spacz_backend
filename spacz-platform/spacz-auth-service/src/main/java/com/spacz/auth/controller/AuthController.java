package com.spacz.auth.controller;

import com.spacz.auth.config.OpenApiConfig;
import com.spacz.auth.dto.AccountResponse;
import com.spacz.auth.dto.AuthResponse;
import com.spacz.auth.dto.ChangePasswordRequest;
import com.spacz.auth.dto.FirebaseClientConfigResponse;
import com.spacz.auth.dto.FirebaseLoginRequest;
import com.spacz.auth.dto.ForgotPinRequest;
import com.spacz.auth.dto.LoginRequest;
import com.spacz.auth.dto.OtpRequest;
import com.spacz.auth.dto.OtpRequestResponse;
import com.spacz.auth.dto.OtpVerifyRequest;
import com.spacz.auth.dto.PinLoginRequest;
import com.spacz.auth.dto.PinRegisterRequest;
import com.spacz.auth.dto.SetPinRequest;
import com.spacz.auth.dto.RefreshTokenRequest;
import com.spacz.auth.dto.RegisterRequest;
import com.spacz.auth.dto.RegisterUserRequest;
import com.spacz.auth.dto.RegisterVendorRequest;
import com.spacz.auth.exception.ApiError;
import com.spacz.auth.security.AuthenticatedUser;
import com.spacz.auth.service.AuthService;
import com.spacz.auth.service.OtpService;
import com.spacz.auth.service.firebase.FirebaseConfigClient;
import com.spacz.auth.service.impl.PinResetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "Email/password and phone-OTP registration and login, token refresh, logout")
public class AuthController {

    private final AuthService authService;
    private final OtpService otpService;
    private final PinResetService pinResetService;
    private final FirebaseConfigClient firebaseConfigClient;

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a student (role USER) or vendor (role VENDOR) with email + password")
    @ApiResponse(responseCode = "201", description = "Registered and logged in")
    @ApiResponse(responseCode = "400", description = "Validation error", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Email or phone already registered", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "Profile service unavailable; nothing was created", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        return authService.register(request);
    }

    @PostMapping("/register/user")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a student (shortcut for role USER)")
    public AuthResponse registerUser(@Valid @RequestBody RegisterUserRequest request) {
        return authService.registerUser(request);
    }

    @PostMapping("/register/vendor")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a vendor (shortcut for role VENDOR)",
            description = "The vendor profile starts as DRAFT; the vendor completes it and submits it for approval.")
    public AuthResponse registerVendor(@Valid @RequestBody RegisterVendorRequest request) {
        return authService.registerVendor(request);
    }

    @PostMapping("/login")
    @Operation(summary = "Log in with email (or phone) and password")
    @ApiResponse(responseCode = "401", description = "INVALID_CREDENTIALS", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "ACCOUNT_SUSPENDED, ACCOUNT_DISABLED or ACCOUNT_LOCKED", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @PostMapping("/otp/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Send a one-time code to a phone number",
            description = "Works for existing and new numbers alike (does not reveal whether an account exists).")
    @ApiResponse(responseCode = "429", description = "OTP_TOO_SOON or OTP_RATE_LIMITED", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public OtpRequestResponse requestOtp(@Valid @RequestBody OtpRequest request, HttpServletRequest http) {
        return otpService.requestCode(request.phone(), http.getRemoteAddr());
    }

    @PostMapping("/otp/verify")
    @Operation(summary = "Verify the code: log in, or register a new phone number")
    @ApiResponse(responseCode = "401", description = "Code invalid or expired", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "422", description = "REGISTRATION_REQUIRED: resend with role (and firstName for USER)", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse verifyOtp(@Valid @RequestBody OtpVerifyRequest request) {
        return otpService.verify(request);
    }

    @PostMapping("/otp/firebase")
    @Operation(summary = "Log in or register with a phone number verified by Firebase Phone Auth",
            description = "Send the Firebase ID token the app receives after the user enters the SMS code. "
                    + "The phone must have been verified in the last 10 minutes.")
    @ApiResponse(responseCode = "401", description = "Firebase token invalid, stale, or without a phone number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "422", description = "REGISTRATION_REQUIRED: resend with role (and firstName for USER)", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "FIREBASE_NOT_CONFIGURED, or Google's keys could not be fetched", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse verifyFirebase(@Valid @RequestBody FirebaseLoginRequest request) {
        return otpService.verifyFirebase(request);
    }

    @GetMapping("/firebase/config")
    @Operation(summary = "Firebase client config for the apps (public values only)",
            description = "Read it at app start. `phoneAuthEnabled` says whether OTP login and Forgot PIN are available. "
                    + "Set by an admin in the admin panel; never contains the service-account key.")
    public FirebaseClientConfigResponse firebaseConfig() {
        return FirebaseClientConfigResponse.of(firebaseConfigClient.current());
    }

    @PostMapping("/pin/forgot")
    @Operation(summary = "Forgot PIN: set a new PIN after verifying the phone number with a Firebase OTP (students and partners)",
            description = "1. Verify the account's phone number with the Firebase SDK (SMS OTP). "
                    + "2. Send its ID token and the new PIN. The old PIN is not needed. The response logs the user in; "
                    + "other sessions are signed out and a lockout is cleared.")
    @ApiResponse(responseCode = "401", description = "Firebase token invalid, stale, or without a phone number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "PIN_RESET_BY_OWNER (incharge), PIN_RESET_NOT_ALLOWED (admin), ACCOUNT_SUSPENDED or ACCOUNT_DISABLED", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "ACCOUNT_NOT_FOUND: no account (of the given accountType) uses this number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "FIREBASE_NOT_CONFIGURED, or Google's keys could not be fetched", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse forgotPin(@Valid @RequestBody ForgotPinRequest request) {
        return pinResetService.resetForgottenPin(request);
    }

    @PostMapping("/pin/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a student (USER) or vendor (VENDOR) account with email/phone and a 4-digit PIN",
            description = "The PIN is stored as a BCrypt hash. Returns tokens; `user.role` is the account type.")
    @ApiResponse(responseCode = "409", description = "Email or phone already registered", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse registerWithPin(@Valid @RequestBody PinRegisterRequest request) {
        return authService.registerWithPin(request);
    }

    @PostMapping("/pin/login")
    @Operation(summary = "Log in with email or phone and the 4-digit PIN (students and vendors)",
            description = "`user.role` in the response identifies the account type. Admin accounts are not accepted.")
    @ApiResponse(responseCode = "401", description = "Invalid email/phone or PIN", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "ACCOUNT_LOCKED after repeated wrong PINs, or the account is suspended", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse loginWithPin(@Valid @RequestBody PinLoginRequest request) {
        return authService.loginWithPin(request);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Exchange a refresh token for a new token pair",
            description = "Refresh tokens are single use. Reusing an already-rotated token revokes all sessions of the account.")
    @ApiResponse(responseCode = "401", description = "Invalid, expired or reused refresh token", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AuthResponse refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return authService.refresh(request.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Revoke a refresh token", description = "Always returns 204. The access token expires on its own.")
    public void logout(@Valid @RequestBody RefreshTokenRequest request) {
        authService.logout(request.refreshToken());
    }

    @GetMapping("/me")
    @Operation(summary = "The authenticated account", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public AccountResponse me(@AuthenticationPrincipal AuthenticatedUser user) {
        return authService.getAccount(user.userId());
    }

    @PutMapping("/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Set or change the password (signs out other sessions)",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public void changePassword(@AuthenticationPrincipal AuthenticatedUser user,
                               @Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(user.userId(), request);
    }

    @PutMapping("/me/pin")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Set or change my login PIN (students and vendors)",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public void setPin(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody SetPinRequest request) {
        authService.setPin(user.userId(), request);
    }

    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete my account (students)",
            description = "Erases the profile and identity documents, releases the phone number and email, disables the "
                    + "account and signs out every session. Bookings and payments remain as anonymous financial records. "
                    + "403 ACCOUNT_DELETION_NOT_SUPPORTED for vendor and admin accounts.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public void deleteMe(@AuthenticationPrincipal AuthenticatedUser user) {
        authService.deleteOwnAccount(user.userId());
    }
}
