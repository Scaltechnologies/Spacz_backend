package com.spacz.studyhall.client.dto;

/**
 * @param profileImageUrl gateway path (or external URL) of the student's photo; resolve with MediaUrls
 */
public record UserSummaryDto(Long userId, String firstName, String lastName, String email, String phone, String city,
                             String spaczId, String profileImageUrl) {
}
