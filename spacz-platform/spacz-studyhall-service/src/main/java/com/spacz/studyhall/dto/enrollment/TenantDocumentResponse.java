package com.spacz.studyhall.dto.enrollment;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * A tenant's ID proof as their partner sees it: type, status and a link to the image (bearer token required).
 */
public record TenantDocumentResponse(
        @Schema(example = "AADHAAR_FRONT") String documentType,
        @Schema(example = "Aadhaar (front)") String label,
        @Schema(example = "PENDING", description = "PENDING / VERIFIED / REJECTED (verified by SPACZ admins)")
        String verificationStatus,
        Instant uploadedAt,
        @Schema(example = "/api/studyhalls/3/enrollments/12/documents/AADHAAR_FRONT/file") String fileUrl) {
}
