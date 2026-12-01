package com.spacz.studyhall.incharge;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.incharge.InchargeService.CreateInchargeRequest;
import com.spacz.studyhall.incharge.InchargeService.InchargeProfile;
import com.spacz.studyhall.incharge.InchargeService.InchargeResponse;
import com.spacz.studyhall.incharge.InchargeService.PinRequest;
import com.spacz.studyhall.incharge.InchargeService.StatusRequest;
import com.spacz.studyhall.incharge.InchargeService.UpdateInchargeRequest;
import com.spacz.studyhall.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Incharge management (owner only) and the incharge's own profile. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Incharges", description = "Study hall staff logins created and managed by the owner")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class InchargeController {

    private final InchargeService inchargeService;

    @GetMapping("/api/vendors/me/incharges")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "My incharges, newest first")
    public List<InchargeResponse> list(@AuthenticationPrincipal AuthenticatedUser owner) {
        return inchargeService.list(owner.userId());
    }

    @GetMapping("/api/vendors/me/incharges/{id}")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "One incharge")
    public InchargeResponse get(@AuthenticationPrincipal AuthenticatedUser owner, @PathVariable Long id) {
        return inchargeService.get(owner.userId(), id);
    }

    @PostMapping("/api/vendors/me/incharges")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Create an incharge: name, email and/or phone, 4-digit PIN and the halls / floors it works in",
            description = "409 when the email or phone already belongs to an account.")
    public InchargeResponse create(@AuthenticationPrincipal AuthenticatedUser owner, @Valid @RequestBody CreateInchargeRequest request) {
        return inchargeService.create(owner.userId(), request);
    }

    @PutMapping("/api/vendors/me/incharges/{id}")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Change the incharge's name, login email/phone and assigned halls / floors")
    public InchargeResponse update(@AuthenticationPrincipal AuthenticatedUser owner, @PathVariable Long id,
                                   @Valid @RequestBody UpdateInchargeRequest request) {
        return inchargeService.update(owner.userId(), id, request);
    }

    @PutMapping("/api/vendors/me/incharges/{id}/pin")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Reset the incharge's PIN (signs it out on every device)")
    public InchargeResponse resetPin(@AuthenticationPrincipal AuthenticatedUser owner, @PathVariable Long id,
                                     @Valid @RequestBody PinRequest request) {
        return inchargeService.resetPin(owner.userId(), id, request.pin());
    }

    @PatchMapping("/api/vendors/me/incharges/{id}/status")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "ACTIVE (activate) or INACTIVE (deactivate, signs it out)")
    public InchargeResponse status(@AuthenticationPrincipal AuthenticatedUser owner, @PathVariable Long id,
                                   @Valid @RequestBody StatusRequest request) {
        return inchargeService.setStatus(owner.userId(), id, request.status());
    }

    @DeleteMapping("/api/vendors/me/incharges/{id}")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Revoke access for good (the record stays, shown as REVOKED)")
    public InchargeResponse revoke(@AuthenticationPrincipal AuthenticatedUser owner, @PathVariable Long id) {
        return inchargeService.revoke(owner.userId(), id);
    }

    @GetMapping("/api/incharge/me")
    @PreAuthorize("hasRole('INCHARGE')")
    @Operation(summary = "The signed-in incharge: who it works for and its assigned halls / floors")
    public InchargeProfile me(@AuthenticationPrincipal AuthenticatedUser incharge) {
        return inchargeService.me(incharge.userId(), incharge.inchargeId());
    }
}
