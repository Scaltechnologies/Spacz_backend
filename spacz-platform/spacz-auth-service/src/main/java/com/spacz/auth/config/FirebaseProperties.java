package com.spacz.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Firebase Phone Auth. The app sends the SMS and checks the code with the Firebase SDK, then hands the
 * resulting Firebase ID token to the server (OTP login and forgot PIN).
 *
 * @param projectId      fallback Firebase project ID, used only while no project is saved in the admin panel
 * @param maxAuthAge     a Firebase sign-in older than this is refused (the phone must have just been verified)
 * @param configCacheTtl how long the admin panel's settings are cached
 */
@ConfigurationProperties(prefix = "spacz.firebase")
public record FirebaseProperties(String projectId, Duration maxAuthAge, Duration configCacheTtl) {

    public FirebaseProperties {
        if (maxAuthAge == null) {
            maxAuthAge = Duration.ofMinutes(10);
        }
        if (configCacheTtl == null) {
            configCacheTtl = Duration.ofSeconds(60);
        }
    }
}
