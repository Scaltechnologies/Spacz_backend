package com.spacz.admin.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * @param path served at this path through the gateway (prefix it with the API base URL for an absolute URL)
 */
@Schema(description = "An uploaded image")
public record MediaUploadResponse(
        @Schema(example = "/api/media/admin/2026/9b2f1c0e8a1d4c7e9f3a5b6c7d8e9f01.jpg") String path,
        @Schema(example = "image/jpeg") String contentType,
        long sizeBytes) {
}
