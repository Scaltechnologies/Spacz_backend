package com.spacz.notification.push;

import com.spacz.notification.config.PushProperties;
import com.spacz.notification.config.SecurityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/** While admin-service has nothing (here: is unreachable), the FCM_CREDENTIALS_* fallback is used. */
class PushCredentialsSourceTest {

    private static final String UNREACHABLE = "http://127.0.0.1:1";

    private static PushCredentialsSource source(PushProperties.Fcm fcm) {
        return new PushCredentialsSource(RestClient.builder(),
                new SecurityProperties(new SecurityProperties.Jwt("x".repeat(32), "spacz-auth"),
                        new SecurityProperties.Internal("internal-key-0123456789")),
                new PushProperties(fcm), Clock.systemUTC(), UNREACHABLE, Duration.ofSeconds(60));
    }

    @Test
    void environmentKeyIsUsedWhenTheAdminPanelHasNone() {
        String json = "{\"type\":\"service_account\",\"project_id\":\"spacz-app\"}";
        PushCredentials credentials = source(new PushProperties.Fcm(
                Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)), null)).current();
        assertThat(credentials.source()).isEqualTo(PushCredentials.ENVIRONMENT);
        assertThat(credentials.serviceAccountJson()).isEqualTo(json);
        assertThat(credentials.usable()).isTrue();
    }

    @Test
    void nothingConfiguredAnywhereMeansPushOff() {
        PushCredentials credentials = source(new PushProperties.Fcm("", "")).current();
        assertThat(credentials.source()).isEqualTo(PushCredentials.NONE);
        assertThat(credentials.usable()).isFalse();
    }

    @Test
    void unreadableEnvironmentKeyMeansPushOff() {
        assertThat(source(new PushProperties.Fcm(null, "/no/such/file.json")).current().usable()).isFalse();
    }
}
