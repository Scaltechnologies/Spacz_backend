package com.spacz.auth.service.firebase;

import com.spacz.auth.config.FirebaseProperties;
import com.spacz.auth.config.ServiceClientFactory;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Settings from the admin panel, cached; the env project ID only while none are saved there. */
class FirebaseConfigClientTest {

    private static final String URL = "http://admin/internal/firebase/config";

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-22T10:00:00Z"));
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };
    private MockRestServiceServer server;

    private FirebaseConfigClient client(String fallbackProject) {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://admin");
        server = MockRestServiceServer.bindTo(builder).build();
        ServiceClientFactory factory = mock(ServiceClientFactory.class);
        when(factory.create(anyString())).thenReturn(builder.build());
        return new FirebaseConfigClient(factory, clock,
                new FirebaseProperties(fallbackProject, null, Duration.ofSeconds(60)), "http://admin");
    }

    @Test
    void usesTheAdminPanelSettingsAndCachesThem() {
        FirebaseConfigClient client = client("env-project");
        server.expect(once(), requestTo(URL)).andRespond(withSuccess(
                "{\"projectId\":\"spacz-app\",\"phoneAuthEnabled\":true,\"webApiKey\":\"AIza\",\"androidAppId\":\"1:2:android:3\","
                        + "\"serviceAccountJson\":\"{secret}\"}", MediaType.APPLICATION_JSON));

        FirebaseSettings settings = client.current();
        assertThat(settings.projectId()).isEqualTo("spacz-app");
        assertThat(settings.webApiKey()).isEqualTo("AIza");
        assertThat(settings.androidAppId()).isEqualTo("1:2:android:3");
        assertThat(settings.phoneAuthAvailable()).isTrue();

        now.set(now.get().plusSeconds(30));
        assertThat(client.current()).isSameAs(settings); // cached: no second request
        server.verify();
    }

    @Test
    void phoneOtpSwitchedOffInTheAdminPanelIsNotAvailable() {
        FirebaseConfigClient client = client("env-project");
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "{\"projectId\":\"spacz-app\",\"phoneAuthEnabled\":false}", MediaType.APPLICATION_JSON));
        assertThat(client.current().phoneAuthAvailable()).isFalse();
    }

    @Test
    void fallsBackToTheEnvProjectOnlyWhileNothingIsSaved() {
        FirebaseConfigClient client = client("env-project");
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertThat(client.current().projectId()).isEqualTo("env-project");

        FirebaseConfigClient unconfigured = client("");
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertThat(unconfigured.current()).isNull();
    }

    @Test
    void keepsTheLastSettingsWhileAdminServiceIsDownAndPicksUpChangesAfterTheTtl() {
        FirebaseConfigClient client = client("");
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "{\"projectId\":\"spacz-app\",\"phoneAuthEnabled\":true}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withServerError());
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "{\"projectId\":\"spacz-live\",\"phoneAuthEnabled\":true}", MediaType.APPLICATION_JSON));

        assertThat(client.current().projectId()).isEqualTo("spacz-app");
        now.set(now.get().plusSeconds(61));
        assertThat(client.current().projectId()).isEqualTo("spacz-app"); // admin-service down: last value kept
        now.set(now.get().plusSeconds(11));                               // retried after the short back-off
        assertThat(client.current().projectId()).isEqualTo("spacz-live");
        server.verify();
    }
}
