package com.spacz.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.spacz.user.entity.StudySlot;

import java.time.Instant;
import java.time.LocalDate;

public record UserProfileResponse(Long id, Long userId, String email, String firstName, String lastName, String phone,
                                  String profileImageUrl, LocalDate dateOfBirth, String city, String state, String bio,
                                  String educationLevel, String preferredCity, StudySlot preferredStudySlot,
                                  Integer dailyStudyHoursGoal, Instant createdAt, Instant updatedAt,
                                  @Schema(description = "Permanent public SPACZ ID (share it with a study hall to be added as a tenant)",
                                          example = "SPZ4K7QX2M") String spaczId) {
}
