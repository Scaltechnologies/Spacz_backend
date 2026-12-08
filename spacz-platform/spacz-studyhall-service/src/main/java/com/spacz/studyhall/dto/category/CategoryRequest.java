package com.spacz.studyhall.dto.category;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CategoryRequest(
        @Schema(example = "Libraries") @NotBlank @Size(max = 60) String name,
        @Size(max = 300) String description,
        @Schema(description = "Public https URL of a square PNG/JPEG icon; the app shows a monogram when empty")
        @Size(max = 500) @Pattern(regexp = "^$|^https?://[^ ]+$", message = "must be an http(s) URL") String iconUrl,
        @Schema(description = "Lower shows first; defaults to 0") @Min(0) @Max(9999) Integer displayOrder,
        @Schema(description = "Defaults to true on create") Boolean active) {
}
