package com.spacz.user.controller;

import com.spacz.user.config.OpenApiConfig;
import com.spacz.user.dto.TenantLookupResponse;
import com.spacz.user.dto.UserProfileResponse;
import com.spacz.user.exception.ApiError;
import com.spacz.user.security.AuthenticatedUser;
import com.spacz.user.service.UserDocumentService;
import com.spacz.user.service.UserProfileService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Profile photos and the partner-side SPACZ ID lookup.
 */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
@Tag(name = "Users - photo & SPACZ ID", description = "Profile photo upload and finding a student by SPACZ ID")
public class UserPhotoController {

    private final UserProfileService profileService;

    @PutMapping(path = "/me/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    @Operation(summary = "Upload or replace my profile photo",
            description = "multipart/form-data with part `file`. JPEG or PNG (checked from content), at most 1.5 MB.")
    @ApiResponse(responseCode = "413", description = "FILE_TOO_LARGE", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "422", description = "EMPTY_FILE / UNSUPPORTED_FILE_TYPE", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public UserProfileResponse uploadPhoto(@AuthenticationPrincipal AuthenticatedUser caller,
                                           @RequestPart("file") MultipartFile file) {
        return profileService.uploadPhoto(caller.userId(), file);
    }

    @DeleteMapping("/me/photo")
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    @Operation(summary = "Remove my profile photo")
    public UserProfileResponse removePhoto(@AuthenticationPrincipal AuthenticatedUser caller) {
        return profileService.removePhoto(caller.userId());
    }

    @GetMapping("/lookup")
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    @Operation(summary = "Find a student by SPACZ ID (partners, incharges, admins)",
            description = "Returns only what a partner needs to confirm the person: name with last initial, photo, "
                    + "city and the last 4 phone digits. Use the returned userId to add them as a tenant.")
    @ApiResponse(responseCode = "404", description = "No student with that SPACZ ID", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "422", description = "INVALID_SPACZ_ID", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public TenantLookupResponse lookup(@RequestParam String spaczId) {
        return profileService.lookupBySpaczId(spaczId);
    }

    @GetMapping("/media/avatars/{userId}/{file:.+}")
    @Operation(summary = "A profile photo (public, unguessable URL; only the user's current photo is served)")
    public ResponseEntity<InputStreamResource> photo(@PathVariable String userId, @PathVariable String file) {
        UserDocumentService.StoredFile stored = profileService.openPhoto(userId + "/" + file);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stored.contentType()))
                .contentLength(stored.sizeBytes())
                // Each upload gets a new file name, so a long cache is safe.
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic())
                .header("X-Content-Type-Options", "nosniff")
                .body(new InputStreamResource(stored.content()));
    }
}
