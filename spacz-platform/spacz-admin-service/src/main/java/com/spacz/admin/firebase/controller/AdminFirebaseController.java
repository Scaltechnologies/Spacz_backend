package com.spacz.admin.firebase.controller;

import com.spacz.admin.firebase.dto.FirebaseDtos.ConfigResponse;
import com.spacz.admin.firebase.dto.FirebaseDtos.UpdateRequest;
import com.spacz.admin.firebase.service.FirebaseConfigService;
import com.spacz.admin.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lets an ADMIN set the Firebase project, client config and service-account key from the admin panel,
 * with no developer or redeploy. auth-service and notification-service apply a change within a minute.
 */
@RestController
@RequestMapping("/api/admin/firebase")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin - Firebase", description = "Firebase project, app config and service-account key (OTP and push)")
public class AdminFirebaseController {

    private final FirebaseConfigService service;

    @GetMapping
    @Operation(summary = "Current Firebase settings; the service-account key is never returned",
            description = "`configured` is false until the settings are saved for the first time.")
    public ConfigResponse get() {
        return service.get();
    }

    @PutMapping
    @Operation(summary = "Save the Firebase settings",
            description = "Leave serviceAccountJson blank to keep the stored key. 422 FIREBASE_KEY_INVALID for a file "
                    + "that is not a service-account key, FIREBASE_PROJECT_MISMATCH when the key belongs to another project.")
    public ConfigResponse update(@Valid @RequestBody UpdateRequest request,
                                 @AuthenticationPrincipal AuthenticatedUser admin) {
        return service.update(request, admin);
    }

    @DeleteMapping("/service-account")
    @Operation(summary = "Remove the stored service-account key (push stops until a new one is uploaded)")
    public ConfigResponse removeServiceAccount(@AuthenticationPrincipal AuthenticatedUser admin) {
        return service.removeServiceAccount(admin);
    }
}
