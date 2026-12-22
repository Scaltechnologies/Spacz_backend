package com.spacz.auth.dto;

import com.spacz.auth.security.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = """
        Sets a new PIN after the user proved they own the account's phone number with a Firebase Phone Auth
        OTP. Verify the number with the Firebase SDK first, then send its ID token
        (`await firebase.auth().currentUser.getIdToken()`) with the new PIN. The response logs the user in.""")
public record ForgotPinRequest(
        @Schema(description = "Firebase ID token, from a phone verification in the last 10 minutes")
        @NotBlank @Size(max = 4096) String idToken,
        @Schema(example = "4821") @NotBlank @Pattern(regexp = ValidationPatterns.PIN,
                message = ValidationPatterns.PIN_MESSAGE) String newPin,
        @Schema(example = "VENDOR", description = "Optional: the app's account type (USER for the student app, VENDOR "
                + "for the partner app). When given, the number must belong to that kind of account.")
        Role accountType) {

    /** Never let the PIN or token reach a log line through toString. */
    @Override
    public String toString() {
        return "ForgotPinRequest[accountType=" + accountType + "]";
    }
}
