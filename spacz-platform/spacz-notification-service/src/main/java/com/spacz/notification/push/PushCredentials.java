package com.spacz.notification.push;

/**
 * The FCM service-account key to send with, and where it came from.
 *
 * @param serviceAccountJson the key file's JSON; null when none is configured
 * @param pushEnabled        false when an admin switched push off in the admin panel
 * @param source             ADMIN_PANEL, ENVIRONMENT (FCM_CREDENTIALS_* fallback) or NONE
 */
public record PushCredentials(String serviceAccountJson, boolean pushEnabled, String source) {

    public static final String ADMIN_PANEL = "ADMIN_PANEL";
    public static final String ENVIRONMENT = "ENVIRONMENT";
    public static final String NONE = "NONE";

    public static PushCredentials none() {
        return new PushCredentials(null, false, NONE);
    }

    public boolean usable() {
        return pushEnabled && serviceAccountJson != null && !serviceAccountJson.isBlank();
    }

    @Override
    public String toString() {
        return "PushCredentials[source=" + source + ", pushEnabled=" + pushEnabled + "]";
    }
}
