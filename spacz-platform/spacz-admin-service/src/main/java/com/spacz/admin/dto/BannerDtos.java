package com.spacz.admin.dto;

import com.spacz.admin.entity.Banner;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;

import java.time.Instant;
import java.util.List;

public final class BannerDtos {

    private BannerDtos() {
    }

    @Schema(description = "Create / replace a banner")
    public record BannerRequest(
            @NotBlank @Size(max = 120) String title,
            @Size(max = 500) String description,
            @NotBlank @URL @Size(max = 500) String imageUrl,
            @Schema(description = "ALL_USERS (default) or STUDY_HALLS") Banner.Audience audience,
            @Size(max = 200) List<@NotNull Long> studyHallIds,
            @NotNull Instant startAt,
            @NotNull Instant endAt,
            @Schema(description = "Defaults to true") Boolean active,
            @Schema(description = "Lower shows first; defaults to 0") Integer displayOrder) {

        @AssertTrue(message = "endAt must be after startAt")
        @Schema(hidden = true)
        public boolean isWindowValid() {
            return startAt == null || endAt == null || endAt.isAfter(startAt);
        }

        @AssertTrue(message = "choose at least one study hall for a study-hall banner")
        @Schema(hidden = true)
        public boolean isAudienceValid() {
            return audience != Banner.Audience.STUDY_HALLS || (studyHallIds != null && !studyHallIds.isEmpty());
        }
    }

    public record BannerResponse(Long id, String title, String description, String imageUrl, Banner.Audience audience,
                                 List<Long> studyHallIds, Instant startAt, Instant endAt, boolean active,
                                 int displayOrder, Banner.Status status, String rejectionReason,
                                 Long submittedByVendorId, boolean live, Instant createdAt, Instant updatedAt) {
        public static BannerResponse from(Banner b, Instant now) {
            return new BannerResponse(b.getId(), b.getTitle(), b.getDescription(), b.getImageUrl(), b.getAudience(),
                    List.copyOf(b.getStudyHallIds()), b.getStartAt(), b.getEndAt(), b.isActive(), b.getDisplayOrder(),
                    b.getStatus(), b.getRejectionReason(), b.getSubmittedByVendorId(), b.isLive(now), b.getCreatedAt(),
                    b.getUpdatedAt());
        }
    }

    /** What the student app needs. */
    public record PublicBanner(Long id, String title, String description, String imageUrl, List<Long> studyHallIds) {
        public static PublicBanner from(Banner b) {
            return new PublicBanner(b.getId(), b.getTitle(), b.getDescription(), b.getImageUrl(),
                    b.getAudience() == Banner.Audience.STUDY_HALLS ? List.copyOf(b.getStudyHallIds()) : List.of());
        }
    }
}
