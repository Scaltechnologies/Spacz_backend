package com.spacz.auth.service.firebase;

import com.spacz.auth.config.FirebaseProperties;
import com.spacz.auth.config.ServiceClientFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Clock;
import java.time.Instant;

/**
 * Fetches the Firebase settings an ADMIN saved in the admin panel (admin-service
 * {@code /internal/firebase/config}) and caches them, so a change applies within the cache TTL without a
 * restart. When admin-service is briefly unreachable the last value is kept; FIREBASE_PROJECT_ID is used
 * only while nothing is saved in the admin panel.
 */
@Slf4j
@Component
public class FirebaseConfigClient {

    private static final long RETRY_AFTER_FAILURE_SECONDS = 10;

    private final RestClient restClient;
    private final Clock clock;
    private final FirebaseProperties properties;

    private FirebaseSettings cached;
    private Instant cachedAt = Instant.EPOCH;
    private boolean everLoaded;

    public FirebaseConfigClient(ServiceClientFactory factory, Clock clock, FirebaseProperties properties,
                                @Value("${spacz.clients.admin-service-url}") String adminUrl) {
        this.restClient = factory.create(adminUrl);
        this.clock = clock;
        this.properties = properties;
    }

    /** The current settings; null when Firebase is configured nowhere. */
    public synchronized FirebaseSettings current() {
        Instant now = clock.instant();
        if (everLoaded && now.isBefore(cachedAt.plus(properties.configCacheTtl()))) {
            return cached;
        }
        try {
            ConfigDto dto = restClient.get().uri("/internal/firebase/config").retrieve().body(ConfigDto.class);
            if (dto != null && dto.projectId() != null && !dto.projectId().isBlank()) {
                return remember(dto.toSettings(), now);
            }
        } catch (HttpClientErrorException.NotFound e) {
            log.debug("No Firebase settings saved in the admin panel yet; using FIREBASE_PROJECT_ID if set");
        } catch (RestClientException e) {
            if (everLoaded) {
                log.warn("Could not refresh the Firebase settings, keeping the last ones: {}", e.getMessage());
                cachedAt = now.minus(properties.configCacheTtl()).plusSeconds(RETRY_AFTER_FAILURE_SECONDS);
                return cached;
            }
            log.warn("Could not fetch the Firebase settings from admin-service: {}", e.getMessage());
        }
        return remember(fallback(), now);
    }

    /** Forget the cache (tests). */
    public synchronized void invalidate() {
        cached = null;
        cachedAt = Instant.EPOCH;
        everLoaded = false;
    }

    private FirebaseSettings fallback() {
        String projectId = properties.projectId();
        return projectId == null || projectId.isBlank() ? null : FirebaseSettings.projectOnly(projectId.trim());
    }

    private FirebaseSettings remember(FirebaseSettings settings, Instant now) {
        cached = settings;
        cachedAt = now;
        everLoaded = true;
        return settings;
    }

    /** The fields of admin-service's InternalConfig auth-service uses (the service-account key is ignored). */
    private record ConfigDto(String projectId, boolean phoneAuthEnabled, String webApiKey, String authDomain,
                             String storageBucket, String messagingSenderId, String webAppId, String androidAppId,
                             String iosAppId, String webVapidKey) {

        FirebaseSettings toSettings() {
            return new FirebaseSettings(projectId.trim(), phoneAuthEnabled, webApiKey, authDomain, storageBucket,
                    messagingSenderId, webAppId, androidAppId, iosAppId, webVapidKey);
        }
    }
}
