package com.spacz.notification.push;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * The push sender the rest of the service uses. It follows the Firebase settings from
 * {@link PushCredentialsSource}: when the admin uploads a new key, switches push on or off, or removes the
 * key, the next push uses the new state, with no restart. A Firebase client is built once per key and
 * reused. Bad or missing credentials never break anything: push is disabled (logged), in-app notifications
 * keep working.
 */
@Slf4j
@Component
public class ReloadablePushSender implements PushSender {

    private static final String APP_NAME_PREFIX = "spacz-notifications-";

    private final PushCredentialsSource credentialsSource;
    private final Function<String, Active> clientFactory;
    private final PushSender disabled = new DisabledPushSender();

    /** The client for the current key, or null when push is off. */
    private Active active;
    /** Fingerprint of the key {@link #active} was built from (or that failed to load), to rebuild only on change. */
    private String activeFingerprint;
    private String source = PushCredentials.NONE;

    @Autowired
    public ReloadablePushSender(PushCredentialsSource credentialsSource) {
        this(credentialsSource, ReloadablePushSender::buildFcm);
    }

    /** For tests: a factory that builds the sender for a key without contacting Google. */
    ReloadablePushSender(PushCredentialsSource credentialsSource, Function<String, Active> clientFactory) {
        this.credentialsSource = credentialsSource;
        this.clientFactory = clientFactory;
    }

    @Override
    public String provider() {
        return current().provider();
    }

    @Override
    public boolean enabled() {
        return current().enabled();
    }

    @Override
    public PushResult send(PushMessage message, List<String> tokens) {
        return current().send(message, tokens);
    }

    /** Firebase project of the key in use; null when push is off. */
    @Override
    public synchronized String projectId() {
        current();
        return active != null ? active.projectId() : null;
    }

    /** ADMIN_PANEL, ENVIRONMENT or NONE. */
    @Override
    public synchronized String credentialsSource() {
        current();
        return source;
    }

    private synchronized PushSender current() {
        PushCredentials credentials = credentialsSource.current();
        source = credentials.source();
        if (!credentials.usable()) {
            if (active != null || activeFingerprint != null) {
                log.warn("Push notifications are now DISABLED ({}). In-app notifications still work.",
                        credentials.pushEnabled() ? "no service-account key" : "switched off in the admin panel");
            }
            close();
            return disabled;
        }
        String fingerprint = fingerprint(credentials.serviceAccountJson());
        if (!fingerprint.equals(activeFingerprint)) {
            close();
            activeFingerprint = fingerprint;
            active = clientFactory.apply(credentials.serviceAccountJson());
            if (active != null) {
                log.info("Push notifications enabled through FCM (Firebase project '{}', key from {})",
                        active.projectId(), credentials.source());
                if (active.projectId() != null && active.projectId().toLowerCase(Locale.ROOT).startsWith("strike")) {
                    log.error("FCM credentials belong to Firebase project '{}', which looks like the Strike app, not SPACZ. "
                            + "SPACZ devices will not receive these pushes.", active.projectId());
                }
            }
        }
        return active != null ? active.sender() : disabled;
    }

    private void close() {
        if (active != null && active.app() != null) {
            try {
                active.app().delete();
            } catch (RuntimeException e) {
                log.debug("Could not delete the previous Firebase app: {}", e.getMessage());
            }
        }
        active = null;
        activeFingerprint = null;
    }

    /** Builds the FCM client for a key; null (push disabled, error logged) when the key cannot be loaded. */
    private static Active buildFcm(String serviceAccountJson) {
        try {
            GoogleCredentials credentials = GoogleCredentials.fromStream(
                    new ByteArrayInputStream(serviceAccountJson.getBytes(StandardCharsets.UTF_8)));
            String projectId = credentials instanceof ServiceAccountCredentials sa ? sa.getProjectId() : null;
            String name = APP_NAME_PREFIX + fingerprint(serviceAccountJson).substring(0, 12);
            FirebaseApp app = FirebaseApp.getApps().stream()
                    .filter(existing -> existing.getName().equals(name))
                    .findFirst()
                    .orElseGet(() -> FirebaseApp.initializeApp(
                            FirebaseOptions.builder().setCredentials(credentials).setProjectId(projectId).build(), name));
            return new Active(new FcmPushSender(FirebaseMessaging.getInstance(app)), app, projectId);
        } catch (IOException | RuntimeException ex) {
            log.error("Push notifications are DISABLED: the Firebase service-account key could not be loaded ({}). "
                    + "Upload a valid key in the admin panel (System → Firebase).", ex.getMessage());
            return null;
        }
    }

    static String fingerprint(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** A ready FCM client: the sender, its Firebase app (deleted when replaced) and project. */
    record Active(PushSender sender, FirebaseApp app, String projectId) {
    }
}
