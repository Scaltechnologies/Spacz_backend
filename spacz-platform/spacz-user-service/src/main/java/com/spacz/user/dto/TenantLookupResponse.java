package com.spacz.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What a partner sees when they look a student up by SPACZ ID, to confirm it is the right person before adding
 * them as a tenant. Deliberately minimal: no email, date of birth, address or full phone number.
 */
@Schema(description = "Minimal student card for a partner confirming a tenant")
public record TenantLookupResponse(
        @Schema(description = "SPACZ account ID to send as userId when adding the tenant") Long userId,
        @Schema(example = "SPZ4K7QX2M") String spaczId,
        @Schema(example = "Asha R.") String displayName,
        String profileImageUrl,
        String city,
        @Schema(description = "Last 4 digits of the phone, to tell people with the same name apart", example = "3210")
        String phoneLast4) {
}
