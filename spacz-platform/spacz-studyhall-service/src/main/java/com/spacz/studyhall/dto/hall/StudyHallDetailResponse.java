package com.spacz.studyhall.dto.hall;

import io.swagger.v3.oas.annotations.media.Schema;

import com.spacz.studyhall.entity.StudyHallStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record StudyHallDetailResponse(Long id, Long vendorId, String vendorBusinessName, String name,
                                      String description, String addressLine, String city, String state,
                                      String pincode, Double latitude, Double longitude, String contactPhone,
                                      String contactEmail, BigDecimal pricePerDay, BigDecimal pricePerMonth,
                                      String rules, StudyHallStatus status, String statusReason,
                                      List<ImageResponse> images, List<AmenityResponse> amenities,
                                      List<ProgramRef> programs, List<OperatingHoursResponse> operatingHours,
                                      List<BlockSummary> blocks, long totalSeats, Instant submittedAt,
                                      Instant approvedAt, Instant createdAt, Instant updatedAt,
                                      String alternatePhone,
                                      @Schema(description = "The hall's profile picture (square)") String logoUrl,
                                      @Schema(description = "Wide banner for the top of the hall page") String bannerUrl,
                                      @Schema(description = "The partner's public business links") VendorLinks vendorLinks,
                                      @Schema(description = "The kind of space the partner picked; null if not set") SpaceTypeRef spaceType) {

    /** Public links of the hall's partner; each is null when not set. */
    public record VendorLinks(String instagramUrl, String linkedinUrl, String websiteUrl) {
    }
}
