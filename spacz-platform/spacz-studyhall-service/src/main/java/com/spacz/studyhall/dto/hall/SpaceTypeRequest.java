package com.spacz.studyhall.dto.hall;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record SpaceTypeRequest(
        @Schema(description = "An active category ID from GET /api/categories", example = "1") @NotNull Long categoryId) {
}
