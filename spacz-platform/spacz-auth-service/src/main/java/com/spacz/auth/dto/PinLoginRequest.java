package com.spacz.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "PIN login with the account's email address or phone number. The response's `user.role` "
        + "tells the app which kind of account signed in.")
public record PinLoginRequest(
        @Schema(example = "asha@example.com") @NotBlank @Size(max = 254) String identifier,
        @Schema(example = "4821") @NotBlank @Pattern(regexp = ValidationPatterns.PIN,
                message = ValidationPatterns.PIN_MESSAGE) String pin) {

    @Override
    public String toString() {
        return "PinLoginRequest[]";
    }
}
