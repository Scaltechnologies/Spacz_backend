package com.spacz.auth.dto;

import com.spacz.auth.security.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "Create a student (USER) or vendor (VENDOR) account with a 4-digit PIN. "
        + "Give an email, a phone number, or both; either can be used to log in.")
public record PinRegisterRequest(
        @Schema(example = "USER", description = "USER (student app) or VENDOR (partner app)") @NotNull Role accountType,
        @Schema(example = "Asha Rao") @NotBlank @Size(max = 120) String name,
        @Schema(example = "asha@example.com") @Email @Size(max = 254) String email,
        @Schema(example = "9876543210") @Pattern(regexp = ValidationPatterns.PHONE,
                message = ValidationPatterns.PHONE_MESSAGE) String phone,
        @Schema(example = "4821") @NotBlank @Pattern(regexp = ValidationPatterns.PIN,
                message = ValidationPatterns.PIN_MESSAGE) String pin,
        @Schema(example = "Focus Study Hall", description = "VENDOR only: business name for the partner profile (optional)")
        @Size(max = 150) String businessName,
        @Schema(example = "Hyderabad", description = "VENDOR only: city for the partner profile (optional)")
        @Size(max = 80) String city) {

    /** Without the optional vendor profile fields (callers that predate them). */
    public PinRegisterRequest(Role accountType, String name, String email, String phone, String pin) {
        this(accountType, name, email, phone, pin, null, null);
    }

    @AssertTrue(message = "an email or a phone number is required")
    @Schema(hidden = true)
    public boolean isIdentifierPresent() {
        return (email != null && !email.isBlank()) || (phone != null && !phone.isBlank());
    }

    /** Never let the PIN reach a log line through toString. */
    @Override
    public String toString() {
        return "PinRegisterRequest[accountType=" + accountType + "]";
    }
}
