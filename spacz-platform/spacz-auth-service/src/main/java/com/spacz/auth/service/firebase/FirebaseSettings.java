package com.spacz.auth.service.firebase;

/**
 * The Firebase settings auth-service needs: the project ID tokens are checked against, whether phone OTP
 * is switched on, and the public client config the apps initialise the Firebase SDK with.
 */
public record FirebaseSettings(String projectId, boolean phoneAuthEnabled, String webApiKey, String authDomain,
                               String storageBucket, String messagingSenderId, String webAppId,
                               String androidAppId, String iosAppId, String webVapidKey) {

    /** Only a project ID, from the FIREBASE_PROJECT_ID fallback. */
    public static FirebaseSettings projectOnly(String projectId) {
        return new FirebaseSettings(projectId, true, null, null, null, null, null, null, null, null);
    }

    /** Phone OTP can be used: a project is known and the admin has not switched it off. */
    public boolean phoneAuthAvailable() {
        return projectId != null && !projectId.isBlank() && phoneAuthEnabled;
    }
}
