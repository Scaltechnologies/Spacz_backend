package com.spacz.studyhall.client.dto;

import java.time.Instant;

/** A student's ID-proof metadata from user-service (never the image itself). */
public record UserDocumentDto(Long id, String documentType, String contentType, long sizeBytes,
                              String verificationStatus, Instant uploadedAt, Instant updatedAt, String reviewNote,
                              Instant reviewedAt) {
}
