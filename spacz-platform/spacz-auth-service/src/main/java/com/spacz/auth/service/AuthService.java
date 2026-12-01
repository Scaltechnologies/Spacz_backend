package com.spacz.auth.service;

import com.spacz.auth.dto.AccountResponse;
import com.spacz.auth.dto.AuthResponse;
import com.spacz.auth.dto.ChangePasswordRequest;
import com.spacz.auth.dto.LoginRequest;
import com.spacz.auth.dto.PinLoginRequest;
import com.spacz.auth.dto.PinRegisterRequest;
import com.spacz.auth.dto.SetPinRequest;
import com.spacz.auth.dto.RegisterRequest;
import com.spacz.auth.dto.RegisterUserRequest;
import com.spacz.auth.dto.RegisterVendorRequest;

public interface AuthService {

    /** Single entry point: dispatches on {@code role}. */
    AuthResponse register(RegisterRequest request);

    AuthResponse registerUser(RegisterUserRequest request);

    AuthResponse registerVendor(RegisterVendorRequest request);

    AuthResponse login(LoginRequest request);

    AuthResponse refresh(String refreshToken);

    void logout(String refreshToken);

    AccountResponse getAccount(Long accountId);

    void changePassword(Long accountId, ChangePasswordRequest request);

    /**
     * A student closes their own account: personal data is erased in user-service, the account is DISABLED,
     * its email and phone are released (the number can register again) and every session is revoked.
     * Bookings and payments stay as anonymous financial records. Students only (403 for vendors and admins).
     */
    void deleteOwnAccount(Long accountId);

    /** Creates a student or vendor account that logs in with email/phone + a 4-digit PIN (BCrypt-hashed). */
    AuthResponse registerWithPin(PinRegisterRequest request);

    /**
     * Email or phone + PIN. The account type comes back in the response (`user.role`). Admin accounts cannot
     * use PIN login; wrong PINs count towards the same lockout as passwords.
     */
    AuthResponse loginWithPin(PinLoginRequest request);

    /** Sets or changes the PIN of the signed-in student or vendor (the current PIN is needed to change it). */
    void setPin(Long accountId, SetPinRequest request);
}
