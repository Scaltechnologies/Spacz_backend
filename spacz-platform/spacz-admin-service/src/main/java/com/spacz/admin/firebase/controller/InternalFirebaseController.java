package com.spacz.admin.firebase.controller;

import com.spacz.admin.firebase.dto.FirebaseDtos.InternalConfig;
import com.spacz.admin.firebase.service.FirebaseConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Called by auth-service and notification-service only (internal API key; the gateway denies
 * /internal/** from outside) to fetch the Firebase settings with the decrypted key.
 */
@RestController
@RequestMapping("/internal/firebase")
@RequiredArgsConstructor
@Tag(name = "Internal - Firebase", description = "Firebase settings for auth-service and notification-service")
@SecurityRequirement(name = "internalApiKey")
public class InternalFirebaseController {

    private final FirebaseConfigService service;

    @GetMapping("/config")
    @Operation(summary = "Firebase settings with the decrypted service-account key; 404 until an admin saves them")
    public ResponseEntity<InternalConfig> config() {
        return service.getInternal().map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }
}
