package com.spacz.notification.push;

import com.spacz.notification.config.PushProperties;
import com.spacz.notification.config.SecurityProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * Where the FCM key comes from. Normally an ADMIN uploads it in the admin panel (admin-service
 * {@code /internal/firebase/config}); it is fetched and cached, so a new key or the push switch applies
 * within the cache TTL without a restart. FCM_CREDENTIALS_BASE64 / FCM_CREDENTIALS_FILE are used only
 * while nothing is saved in the admin panel. When admin-service is briefly unreachable the last value is kept.
 */
@Slf4j
@Component
public class PushCredentialsSource {

    private static final long RETRY_AFTER_FAILURE_SECONDS = 10;

    private final RestClient restClient;
    private final PushProperties properties;
    private final Clock clock;
    private final Duration cacheTtl;

    private PushCredentials cached;
    private Instant cachedAt = Instant.EPOCH;

    public PushCredentialsSource(RestClient.Builder builder, SecurityProperties securityProperties,
                                 PushProperties properties, Clock clock,
                                 @Value("${spacz.clients.admin-service-url:http://localhost:8084}") String adminUrl,
                                 @Value("${spacz.push.config-cache-ttl:60s}") Duration cacheTtl) {
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2)).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(http);
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.restClient = builder.clone()
                .baseUrl(adminUrl)
                .requestFactory(requestFactory)
                .defaultHeader("X-Internal-Api-Key", securityProperties.internal().apiKey())
                .defaultHeader("X-Source-Service", "notification-service")
                .build();
        this.properties = properties;
        this.clock = clock;
        this.cacheTtl = cacheTtl;
    }

    public synchronized PushCredentials current() {
        Instant now = clock.instant();
        if (cached != null && now.isBefore(cachedAt.plus(cacheTtl))) {
            return cached;
        }
        try {
            ConfigDto dto = restClient.get().uri("/internal/firebase/config").retrieve().body(ConfigDto.class);
            if (dto != null) {
                return remember(new PushCredentials(dto.serviceAccountJson(), dto.pushEnabled(), PushCredentials.ADMIN_PANEL), now);
            }
        } catch (HttpClientErrorException.NotFound e) {
            log.debug("No Firebase settings saved in the admin panel yet; using FCM_CREDENTIALS_* if set");
        } catch (RestClientException e) {
            if (cached != null) {
                log.warn("Could not refresh the Firebase settings, keeping the last ones: {}", e.getMessage());
                cachedAt = now.minus(cacheTtl).plusSeconds(RETRY_AFTER_FAILURE_SECONDS);
                return cached;
            }
            log.warn("Could not fetch the Firebase settings from admin-service: {}", e.getMessage());
        }
        return remember(fromEnvironment(), now);
    }

    /** Forget the cache (tests). */
    public synchronized void invalidate() {
        cached = null;
        cachedAt = Instant.EPOCH;
    }

    private PushCredentials fromEnvironment() {
        PushProperties.Fcm fcm = properties.fcmOrEmpty();
        if (!fcm.configured()) {
            return PushCredentials.none();
        }
        try {
            String json = fcm.credentialsBase64() != null && !fcm.credentialsBase64().isBlank()
                    ? new String(Base64.getMimeDecoder().decode(fcm.credentialsBase64().trim()), StandardCharsets.UTF_8)
                    : Files.readString(Path.of(fcm.credentialsFile().trim()), StandardCharsets.UTF_8);
            return new PushCredentials(json, true, PushCredentials.ENVIRONMENT);
        } catch (IOException | IllegalArgumentException e) {
            log.error("Push notifications are DISABLED: FCM_CREDENTIALS_BASE64 / FCM_CREDENTIALS_FILE could not be read ({})",
                    e.getMessage());
            return PushCredentials.none();
        }
    }

    private PushCredentials remember(PushCredentials credentials, Instant now) {
        cached = credentials;
        cachedAt = now;
        return credentials;
    }

    /** The fields of admin-service's InternalConfig notification-service uses. */
    private record ConfigDto(String serviceAccountJson, boolean pushEnabled) {
        @Override
        public String toString() {
            return "ConfigDto[pushEnabled=" + pushEnabled + "]";
        }
    }
}
