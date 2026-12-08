package com.spacz.user.dto.internal;

/**
 * Minimal student details other services may show (e.g. a vendor's booking list).
 * {@code profileImageUrl} is a gateway path (or an external URL); the caller resolves it against its own host.
 */
public record UserSummaryResponse(Long userId, String firstName, String lastName, String email, String phone,
                                  String city, String spaczId, String profileImageUrl) {
}
