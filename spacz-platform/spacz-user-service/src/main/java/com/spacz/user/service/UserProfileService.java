package com.spacz.user.service;

import com.spacz.user.dto.UpdateUserProfileRequest;
import com.spacz.user.dto.UserProfileResponse;
import com.spacz.user.dto.internal.CreateUserProfileRequest;
import com.spacz.user.dto.internal.UserSummaryResponse;

import com.spacz.user.dto.TenantLookupResponse;
import org.springframework.web.multipart.MultipartFile;
import java.util.Collection;
import java.util.List;

public interface UserProfileService {

    UserProfileResponse getProfile(Long userId);

    UserProfileResponse updateProfile(Long userId, UpdateUserProfileRequest request);

    /**
     * Idempotent: returns the existing profile if one exists for the userId.
     *
     * @return the profile and whether it was created by this call
     */
    CreationResult createProfile(CreateUserProfileRequest request);

    List<UserSummaryResponse> getSummaries(Collection<Long> userIds);

    /** Uploads or replaces the caller's profile photo (JPEG/PNG, checked from content). */
    UserProfileResponse uploadPhoto(Long userId, MultipartFile file);

    /** Removes the caller's profile photo (initials are shown instead). */
    UserProfileResponse removePhoto(Long userId);

    /** A stored profile photo by {@code <userId>/<file>}; 404 unless it is some user's current photo. */
    UserDocumentService.StoredFile openPhoto(String userIdAndFile);

    /** Partner-side lookup of a student by SPACZ ID; minimal details only. 404 when no such ID. */
    TenantLookupResponse lookupBySpaczId(String spaczId);

    /**
     * Internal (service-to-service) lookup of a student by SPACZ ID, e.g. to verify the recipient of a membership
     * transfer. 422 INVALID_SPACZ_ID for malformed input; 404 when no live account has that ID (erased accounts
     * keep their code but count as not found).
     */
    UserSummaryResponse findSummaryBySpaczId(String spaczId);

    record CreationResult(UserProfileResponse profile, boolean created) {
    }
}
