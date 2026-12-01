package com.spacz.admin.controller;

import com.spacz.admin.config.OpenApiConfig;
import com.spacz.admin.dto.MediaUploadResponse;
import com.spacz.admin.exception.ApiError;
import com.spacz.admin.service.MediaImageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;

@RestController
@RequiredArgsConstructor
@Tag(name = "Admin - Media", description = "Images for offers and announcements")
public class MediaController {

    private final MediaImageService mediaImageService;

    @PostMapping(value = "/api/admin/media/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Upload an image (JPEG or PNG, at most about 1.8 MB)",
            description = "Multipart field `file`. Returns the path it is served at; save the gateway URL of that path "
                    + "as the offer's or announcement's imageUrl.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    @ApiResponse(responseCode = "422", description = "EMPTY_FILE, FILE_TOO_LARGE or UNSUPPORTED_FILE_TYPE", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public MediaUploadResponse upload(@RequestPart("file") MultipartFile file) {
        return mediaImageService.upload(file);
    }

    @GetMapping("/api/media/admin/{year}/{file:.+}")
    @Operation(summary = "An uploaded offer or announcement image (public)")
    public ResponseEntity<InputStreamResource> image(@PathVariable String year, @PathVariable String file) {
        MediaImageService.StoredImage image = mediaImageService.open(year, file);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .contentLength(image.sizeBytes())
                // names are random and never reused, so the content never changes
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic().immutable())
                .body(new InputStreamResource(image.content()));
    }
}
