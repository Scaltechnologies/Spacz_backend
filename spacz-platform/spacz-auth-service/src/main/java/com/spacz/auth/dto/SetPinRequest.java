package com.spacz.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

@Schema(description = "Set or change the login PIN of the signed-in student or vendor account.")
public record SetPinRequest(
        @Schema(description = "Required when a PIN is already set") @Pattern(regexp = ValidationPatterns.PIN,
                message = ValidationPatterns.PIN_MESSAGE) String currentPin,
        @Schema(example = "4821") @NotBlank @Pattern(regexp = ValidationPatterns.PIN,
                message = ValidationPatterns.PIN_MESSAGE) String newPin) {

    @Override
    public String toString() {
        return "SetPinRequest[]";
    }
}
