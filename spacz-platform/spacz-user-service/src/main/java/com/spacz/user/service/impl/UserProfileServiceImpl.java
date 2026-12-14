package com.spacz.user.service.impl;

import com.spacz.user.dto.UpdateUserProfileRequest;
import com.spacz.user.dto.UserProfileResponse;
import com.spacz.user.dto.internal.CreateUserProfileRequest;
import com.spacz.user.dto.internal.UserSummaryResponse;
import com.spacz.user.entity.ActivityType;
import com.spacz.user.entity.UserProfile;
import com.spacz.user.exception.ResourceNotFoundException;
import com.spacz.user.mapper.UserMapper;
import com.spacz.user.repository.UserProfileRepository;
import com.spacz.user.notify.UserNotifier;
import com.spacz.user.service.ActivityService;
import com.spacz.user.service.UserProfileService;
import com.spacz.user.dto.TenantLookupResponse;
import com.spacz.user.exception.BusinessRuleException;
import com.spacz.user.exception.SpaczException;
import com.spacz.user.service.UserDocumentService;
import com.spacz.user.storage.DocumentStorage;
import com.spacz.user.storage.StorageProperties;
import com.spacz.user.support.SpaczIds;
import com.spacz.user.support.UserMediaUrls;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserProfileServiceImpl implements UserProfileService {

    private final UserProfileRepository profileRepository;
    private final ActivityService activityService;
    private final UserMapper mapper;
    private final UserNotifier notifier;
    private final DocumentStorage storage;
    private final StorageProperties storageProperties;

    @Override
    @Transactional(readOnly = true)
    public UserProfileResponse getProfile(Long userId) {
        return mapper.toResponse(find(userId));
    }

    @Override
    @Transactional
    public UserProfileResponse updateProfile(Long userId, UpdateUserProfileRequest request) {
        UserProfile profile = find(userId);
        profile.setFirstName(request.firstName().trim());
        profile.setLastName(trimToNull(request.lastName()));
        profile.setPhone(trimToNull(request.phone()));
        // The photo itself is managed through PUT/DELETE /me/photo. Sending back the URL we returned (or leaving it
        // out) keeps it; only an explicit external URL replaces an uploaded photo.
        String requestedImage = trimToNull(request.profileImageUrl());
        if (requestedImage != null && !requestedImage.contains(UserMediaUrls.AVATAR_PREFIX)) {
            String previousKey = UserMediaUrls.storageKeyOf(profile.getProfileImageUrl());
            profile.setProfileImageUrl(requestedImage);
            if (previousKey != null) {
                afterCommit(() -> deleteQuietly(previousKey), () -> { });
            }
        }
        profile.setDateOfBirth(request.dateOfBirth());
        profile.setCity(trimToNull(request.city()));
        profile.setState(trimToNull(request.state()));
        profile.setBio(trimToNull(request.bio()));
        profile.setEducationLevel(trimToNull(request.educationLevel()));
        profile.setPreferredCity(trimToNull(request.preferredCity()));
        profile.setPreferredStudySlot(request.preferredStudySlot());
        profile.setDailyStudyHoursGoal(request.dailyStudyHoursGoal());
        activityService.record(userId, ActivityType.PROFILE_UPDATED, "Profile updated", "USER_PROFILE", profile.getId());
        notifier.profileUpdated(userId, profile.getId());
        return mapper.toResponse(profileRepository.saveAndFlush(profile));
    }

    @Override
    @Transactional
    public CreationResult createProfile(CreateUserProfileRequest request) {
        Optional<UserProfile> existing = profileRepository.findByUserId(request.userId());
        if (existing.isPresent()) {
            return new CreationResult(mapper.toResponse(existing.get()), false);
        }
        UserProfile profile = UserProfile.create(request.userId(), request.email(), request.firstName());
        profile.setLastName(request.lastName());
        profile.setPhone(request.phone());
        profile.setCity(request.city());
        profile.setPreferredCity(request.city());
        UserProfile saved = profileRepository.saveAndFlush(profile);
        // The id only exists after the INSERT; the code is derived from it, so it is unique by construction.
        saved.assignSpaczId(SpaczIds.of(saved.getId()));
        saved = profileRepository.saveAndFlush(saved);
        activityService.record(request.userId(), ActivityType.PROFILE_CREATED, "Welcome to SPACZ", "USER_PROFILE",
                saved.getId());
        return new CreationResult(mapper.toResponse(saved), true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserSummaryResponse> getSummaries(Collection<Long> userIds) {
        if (userIds.isEmpty()) {
            return List.of();
        }
        return profileRepository.findByUserIdIn(userIds).stream().map(mapper::toSummary).toList();
    }

    @Override
    @Transactional
    public UserProfileResponse uploadPhoto(Long userId, MultipartFile file) {
        UserProfile profile = find(userId);
        byte[] bytes = readImage(file);
        String contentType = UserDocumentServiceImpl.detectImageType(bytes);
        if (contentType == null) {
            throw new BusinessRuleException("UNSUPPORTED_FILE_TYPE", "Only JPEG and PNG images are allowed");
        }
        String fileName = userId + "/" + UUID.randomUUID() + (contentType.equals("image/png") ? ".png" : ".jpg");
        String key = "avatars/" + fileName;
        try {
            storage.store(key, new ByteArrayInputStream(bytes));
        } catch (IOException ex) {
            log.error("Storing profile photo for user {} failed", userId, ex);
            throw new SpaczException(HttpStatus.INTERNAL_SERVER_ERROR, "STORAGE_ERROR",
                    "The photo could not be saved. Please try again.");
        }
        String previousKey = UserMediaUrls.storageKeyOf(profile.getProfileImageUrl());
        profile.setProfileImageUrl(UserMediaUrls.AVATAR_PREFIX + fileName);
        UserProfile saved;
        try {
            saved = profileRepository.saveAndFlush(profile);
        } catch (RuntimeException ex) {
            deleteQuietly(key);
            throw ex;
        }
        afterCommit(() -> {
            if (previousKey != null) deleteQuietly(previousKey);
        }, () -> deleteQuietly(key));
        activityService.record(userId, ActivityType.PROFILE_UPDATED, "Profile photo updated", "USER_PROFILE", saved.getId());
        return mapper.toResponse(saved);
    }

    @Override
    @Transactional
    public UserProfileResponse removePhoto(Long userId) {
        UserProfile profile = find(userId);
        String previousKey = UserMediaUrls.storageKeyOf(profile.getProfileImageUrl());
        profile.setProfileImageUrl(null);
        UserProfile saved = profileRepository.saveAndFlush(profile);
        if (previousKey != null) {
            afterCommit(() -> deleteQuietly(previousKey), () -> { });
        }
        return mapper.toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public UserDocumentService.StoredFile openPhoto(String userIdAndFile) {
        if (!UserMediaUrls.isValidAvatarKey(userIdAndFile)) {
            throw new ResourceNotFoundException("Photo not found");
        }
        Long ownerId = Long.valueOf(userIdAndFile.substring(0, userIdAndFile.indexOf('/')));
        // Only a user's *current* photo is served, so replaced/removed photos stop resolving immediately.
        String stored = profileRepository.findByUserId(ownerId).map(UserProfile::getProfileImageUrl).orElse(null);
        if (stored == null || !stored.equals(UserMediaUrls.AVATAR_PREFIX + userIdAndFile)) {
            throw new ResourceNotFoundException("Photo not found");
        }
        String key = "avatars/" + userIdAndFile;
        try {
            long size = storage.size(key);
            return new UserDocumentService.StoredFile(key.endsWith(".png") ? "image/png" : "image/jpeg", size,
                    storage.open(key));
        } catch (IOException ex) {
            throw new ResourceNotFoundException("Photo not found");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public TenantLookupResponse lookupBySpaczId(String spaczId) {
        String canonical = SpaczIds.normalize(spaczId);
        if (canonical == null) {
            throw new BusinessRuleException("INVALID_SPACZ_ID",
                    "That is not a valid SPACZ ID. It looks like SPZ followed by 7 letters/numbers, e.g. SPZ4K7QX2M.");
        }
        UserProfile p = profileRepository.findBySpaczId(canonical)
                .orElseThrow(() -> new ResourceNotFoundException("No student has the SPACZ ID " + canonical));
        String last = p.getLastName() == null || p.getLastName().isBlank() ? "" : " " + p.getLastName().strip().charAt(0) + ".";
        String digits = p.getPhone() == null ? "" : p.getPhone().replaceAll("\\D", "");
        return new TenantLookupResponse(p.getUserId(), p.getSpaczId(), p.getFirstName() + last,
                UserMediaUrls.resolve(p.getProfileImageUrl()), p.getCity(),
                digits.length() >= 4 ? digits.substring(digits.length() - 4) : null);
    }

    @Override
    @Transactional(readOnly = true)
    public UserSummaryResponse findSummaryBySpaczId(String spaczId) {
        String canonical = SpaczIds.normalize(spaczId);
        if (canonical == null) {
            throw new BusinessRuleException("INVALID_SPACZ_ID",
                    "That is not a valid SPACZ ID. It looks like SPZ followed by 7 letters/numbers, e.g. SPZ4K7QX2M.");
        }
        return profileRepository.findBySpaczId(canonical)
                .filter(p -> !AccountErasureServiceImpl.isErased(p))
                .map(mapper::toSummary)
                .orElseThrow(() -> new ResourceNotFoundException("No student has the SPACZ ID " + canonical));
    }

    private byte[] readImage(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessRuleException("EMPTY_FILE", "Please choose an image to upload");
        }
        if (file.getSize() > storageProperties.maxFileBytes()) {
            throw new SpaczException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                    "The image must be at most " + (storageProperties.maxFileBytes() / 1024) + " KB");
        }
        try {
            return file.getBytes();
        } catch (IOException ex) {
            throw new BusinessRuleException("UPLOAD_FAILED", "The file could not be read");
        }
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (IOException | RuntimeException ex) {
            log.warn("Could not delete stored photo {}", key, ex);
        }
    }

    private static void afterCommit(Runnable onCommit, Runnable onRollback) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            onCommit.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) onCommit.run(); else onRollback.run();
            }
        });
    }

    private UserProfile find(Long userId) {
        return profileRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User profile", userId));
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
