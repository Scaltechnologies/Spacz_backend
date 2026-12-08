package com.spacz.studyhall.dto.enrollment;

/**
 * @param account true = SPACZ account (details from user-service); false = walk-in guest added by the vendor
 */
public record StudentInfo(Long userId, String name, String phone, String email, boolean account,
                          @io.swagger.v3.oas.annotations.media.Schema(description = "Permanent public SPACZ ID (accounts only)")
                          String spaczId,
                          String profileImageUrl) {

    /** A SPACZ account's details from user-service. */
    public static StudentInfo of(com.spacz.studyhall.client.dto.UserSummaryDto s, String name) {
        return new StudentInfo(s.userId(), name, s.phone(), s.email(), true, s.spaczId(),
                com.spacz.studyhall.storage.MediaUrls.resolve(s.profileImageUrl()));
    }
}
