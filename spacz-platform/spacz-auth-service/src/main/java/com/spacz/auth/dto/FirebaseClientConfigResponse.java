package com.spacz.auth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.spacz.auth.service.firebase.FirebaseSettings;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What the apps need to start Firebase and choose their OTP flow. All values are public by Firebase's
 * design (they ship inside every app); the service-account key never leaves the server.
 */
@Schema(description = "Firebase client config. `phoneAuthEnabled` false: Firebase OTP is not available "
        + "(hide 'Forgot PIN' / OTP login, or show 'try again later').")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FirebaseClientConfigResponse(
        boolean phoneAuthEnabled,
        @Schema(example = "spacz-app") String projectId,
        String apiKey,
        @Schema(example = "spacz-app.firebaseapp.com") String authDomain,
        String storageBucket,
        String messagingSenderId,
        @Schema(description = "Web app ID (admin panel / web)") String webAppId,
        String androidAppId,
        String iosAppId,
        @Schema(description = "Web push certificate (VAPID) key for browser notifications") String vapidKey) {

    public static FirebaseClientConfigResponse of(FirebaseSettings s) {
        if (s == null) {
            return new FirebaseClientConfigResponse(false, null, null, null, null, null, null, null, null, null);
        }
        return new FirebaseClientConfigResponse(s.phoneAuthAvailable(), s.projectId(), s.webApiKey(), s.authDomain(),
                s.storageBucket(), s.messagingSenderId(), s.webAppId(), s.androidAppId(), s.iosAppId(), s.webVapidKey());
    }
}
