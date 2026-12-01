package com.spacz.auth.controller.internal;

import com.spacz.auth.config.OpenApiConfig;
import com.spacz.auth.dto.AccountResponse;
import com.spacz.auth.dto.ValidationPatterns;
import com.spacz.auth.entity.AccountStatus;
import com.spacz.auth.service.impl.InchargeAccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Incharge logins, managed by studyhall-service on behalf of the authenticated owner (`ownerId`). Internal only:
 * the gateway denies /internal/** and the internal API key is required.
 */
@RestController
@RequestMapping("/internal/owners/{ownerId}/incharges")
@RequiredArgsConstructor
@Tag(name = "Internal - Incharges", description = "Owner-managed incharge (staff) logins")
@SecurityRequirement(name = OpenApiConfig.INTERNAL_KEY)
public class InternalInchargeController {

    private final InchargeAccountService inchargeAccountService;

    public record CreateInchargeAccountRequest(@Email @Size(max = 254) String email,
                                               @Pattern(regexp = ValidationPatterns.PHONE, message = ValidationPatterns.PHONE_MESSAGE) String phone,
                                               @NotBlank @Pattern(regexp = ValidationPatterns.PIN, message = ValidationPatterns.PIN_MESSAGE) String pin) {
        @Override
        public String toString() {
            return "CreateInchargeAccountRequest[]";
        }
    }

    public record ContactRequest(@Email @Size(max = 254) String email,
                                 @Pattern(regexp = ValidationPatterns.PHONE, message = ValidationPatterns.PHONE_MESSAGE) String phone) {
    }

    public record PinRequest(@NotBlank @Pattern(regexp = ValidationPatterns.PIN, message = ValidationPatterns.PIN_MESSAGE) String pin) {
        @Override
        public String toString() {
            return "PinRequest[]";
        }
    }

    public record StatusRequest(@NotNull AccountStatus status) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create an incharge login (email and/or phone + 4-digit PIN) for the owner")
    public AccountResponse create(@PathVariable Long ownerId, @Valid @RequestBody CreateInchargeAccountRequest request) {
        return inchargeAccountService.create(ownerId, request.email(), request.phone(), request.pin());
    }

    @PutMapping("/{inchargeId}/contact")
    @Operation(summary = "Change the incharge's login email / phone")
    public AccountResponse contact(@PathVariable Long ownerId, @PathVariable Long inchargeId, @Valid @RequestBody ContactRequest request) {
        return inchargeAccountService.updateContact(ownerId, inchargeId, request.email(), request.phone());
    }

    @PutMapping("/{inchargeId}/pin")
    @Operation(summary = "Reset the incharge's PIN (clears a lockout and signs the incharge out)")
    public AccountResponse pin(@PathVariable Long ownerId, @PathVariable Long inchargeId, @Valid @RequestBody PinRequest request) {
        return inchargeAccountService.resetPin(ownerId, inchargeId, request.pin());
    }

    @PatchMapping("/{inchargeId}/status")
    @Operation(summary = "ACTIVE, SUSPENDED (deactivated) or DISABLED (access revoked for good)")
    public AccountResponse status(@PathVariable Long ownerId, @PathVariable Long inchargeId, @Valid @RequestBody StatusRequest request) {
        return inchargeAccountService.setStatus(ownerId, inchargeId, request.status());
    }
}
