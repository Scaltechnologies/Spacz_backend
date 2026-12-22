package com.spacz.admin.firebase.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.time.Instant;
import java.util.List;

/** Request/response shapes of the Firebase settings API. */
public final class FirebaseDtos {

    /** Firebase project IDs: 6–30 lowercase letters, digits and hyphens (or blank: taken from the key). */
    public static final String PROJECT_ID = "^(|[a-z][a-z0-9-]{4,28}[a-z0-9])$";

    private FirebaseDtos() {
    }

    /**
     * Every field except the project ID is optional. A blank {@code serviceAccountJson} keeps the stored
     * key: the admin never sees it again after saving it. Blank client-config fields are cleared.
     */
    @Schema(description = "Firebase settings. Leave serviceAccountJson blank to keep the stored key.")
    public record UpdateRequest(
            @Schema(example = "spacz-app", description = "Firebase console → Project settings → General → Project ID. "
                    + "May be left blank when serviceAccountJson is given: it is then taken from the key.")
            @Pattern(regexp = PROJECT_ID, message = "must be a Firebase project ID (lowercase letters, digits, hyphens)")
            String projectId,
            @Schema(description = "Web API key (Project settings → General → Your apps → Web app)") @Size(max = 200) String webApiKey,
            @Schema(example = "spacz-app.firebaseapp.com") @Size(max = 200) String authDomain,
            @Schema(example = "spacz-app.appspot.com") @Size(max = 200) String storageBucket,
            @Schema(example = "123456789012") @Size(max = 50) String messagingSenderId,
            @Schema(example = "1:123456789012:web:abc123") @Size(max = 200) String webAppId,
            @Schema(example = "1:123456789012:android:abc123") @Size(max = 200) String androidAppId,
            @Schema(example = "1:123456789012:ios:abc123") @Size(max = 200) String iosAppId,
            @Schema(description = "Web push certificate key pair (Cloud Messaging → Web configuration)") @Size(max = 200) String webVapidKey,
            @Schema(description = "Contents of the service-account JSON file (Project settings → Service accounts → "
                    + "Generate new private key). Blank keeps the stored key.")
            @Size(max = 20_000) String serviceAccountJson,
            @Schema(description = "Phone OTP through Firebase (login, sign-up, forgot PIN). Default true.") Boolean phoneAuthEnabled,
            @Schema(description = "Push notifications through FCM. Default true.") Boolean pushEnabled) {

        @Override
        public String toString() {
            return "UpdateRequest[projectId=" + projectId + "]";
        }
    }

    /** Admin-facing view. The service-account key is never returned, only facts about it. */
    @Builder
    public record ConfigResponse(
            @Schema(description = "False until an admin saves the settings for the first time") boolean configured,
            String projectId,
            String webApiKey,
            String authDomain,
            String storageBucket,
            String messagingSenderId,
            String webAppId,
            String androidAppId,
            String iosAppId,
            String webVapidKey,
            boolean serviceAccountConfigured,
            @Schema(example = "firebase-adminsdk-abc@spacz-app.iam.gserviceaccount.com") String serviceAccountEmail,
            @Schema(description = "Last 4 characters of the key ID, to recognise which key is stored") String serviceAccountKeyIdMasked,
            boolean phoneAuthEnabled,
            boolean pushEnabled,
            @Schema(description = "Things to check, e.g. a project that looks like it belongs to another app") List<String> warnings,
            Long updatedBy,
            Instant updatedAt) {

        public static ConfigResponse notConfigured() {
            return ConfigResponse.builder().configured(false).warnings(List.of()).build();
        }
    }

    /** Internal-only, decrypted: returned solely to auth-service and notification-service over the private network. */
    @Builder
    public record InternalConfig(
            String projectId,
            String webApiKey,
            String authDomain,
            String storageBucket,
            String messagingSenderId,
            String webAppId,
            String androidAppId,
            String iosAppId,
            String webVapidKey,
            String serviceAccountJson,
            boolean phoneAuthEnabled,
            boolean pushEnabled,
            Instant updatedAt) {

        @Override
        public String toString() {
            return "InternalConfig[projectId=" + projectId + "]";
        }
    }
}
