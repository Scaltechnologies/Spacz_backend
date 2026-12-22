package com.spacz.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.admin.client.AuthServiceClient;
import com.spacz.admin.client.StudyHallServiceClient;
import com.spacz.admin.client.UserServiceClient;
import com.spacz.admin.firebase.entity.FirebaseConfig;
import com.spacz.admin.firebase.repository.FirebaseConfigRepository;
import com.spacz.admin.support.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Firebase settings: admin-only, key stored encrypted and never returned, served decrypted only internally. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FirebaseSettingsApiTest {

    private static final String ADMIN = TestTokens.bearer(1, "ADMIN");
    private static final String VENDOR = TestTokens.bearer(2, "VENDOR");
    private static final String INTERNAL_KEY = "test-internal-api-key-0123456789";
    private static final String PRIVATE_KEY = "-----BEGIN PRIVATE KEY-----\\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASC\\n-----END PRIVATE KEY-----\\n";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private FirebaseConfigRepository repository;

    @MockitoBean
    private AuthServiceClient authClient;
    @MockitoBean
    private UserServiceClient userClient;
    @MockitoBean
    private StudyHallServiceClient studyHallClient;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void onlyAdminsCanReadOrChangeTheSettings() throws Exception {
        mvc.perform(get("/api/admin/firebase")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/firebase").header(HttpHeaders.AUTHORIZATION, VENDOR)).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/firebase").header(HttpHeaders.AUTHORIZATION, VENDOR)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("projectId", "spacz-app"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/internal/firebase/config")).andExpect(status().isUnauthorized());
    }

    @Test
    void notConfiguredUntilSaved() throws Exception {
        mvc.perform(get("/api/admin/firebase").header(HttpHeaders.AUTHORIZATION, ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false));
        mvc.perform(get("/internal/firebase/config").header("X-Internal-Api-Key", INTERNAL_KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void keyIsStoredEncryptedNeverReturnedAndKeptWhenLeftBlank() throws Exception {
        Map<String, Object> body = settings("spacz-app");
        body.put("serviceAccountJson", serviceAccount("spacz-app", "key-id-abcd1234"));
        save(body).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.projectId").value("spacz-app"))
                .andExpect(jsonPath("$.webApiKey").value("AIzaSyTestKey"))
                .andExpect(jsonPath("$.androidAppId").value("1:1234:android:abcd"))
                .andExpect(jsonPath("$.serviceAccountConfigured").value(true))
                .andExpect(jsonPath("$.serviceAccountEmail").value("firebase-adminsdk@spacz-app.iam.gserviceaccount.com"))
                .andExpect(jsonPath("$.serviceAccountKeyIdMasked").value(endsWith("1234")))
                .andExpect(jsonPath("$.phoneAuthEnabled").value(true))
                .andExpect(jsonPath("$.pushEnabled").value(true))
                .andExpect(content().string(not(containsString("PRIVATE KEY"))));

        FirebaseConfig stored = repository.findBySingletonTrue().orElseThrow();
        String ciphertext = stored.getServiceAccountEncrypted();
        assertThat(ciphertext).doesNotContain("PRIVATE KEY").doesNotContain("spacz-app");

        // Saved again without a key and with push off: the key stays, the switch changes.
        Map<String, Object> update = settings("spacz-app");
        update.put("pushEnabled", false);
        update.put("webApiKey", "");
        save(update).andExpect(status().isOk())
                .andExpect(jsonPath("$.pushEnabled").value(false))
                .andExpect(jsonPath("$.webApiKey").doesNotExist())
                .andExpect(jsonPath("$.serviceAccountConfigured").value(true));
        assertThat(repository.findBySingletonTrue().orElseThrow().getServiceAccountEncrypted()).isEqualTo(ciphertext);
        assertThat(repository.count()).isEqualTo(1);

        mvc.perform(get("/internal/firebase/config").header("X-Internal-Api-Key", INTERNAL_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value("spacz-app"))
                .andExpect(jsonPath("$.pushEnabled").value(false))
                .andExpect(jsonPath("$.phoneAuthEnabled").value(true))
                .andExpect(jsonPath("$.serviceAccountJson").value(containsString("PRIVATE KEY")));
    }

    @Test
    void projectIdIsTakenFromTheKeyWhenLeftBlank() throws Exception {
        save(Map.of("projectId", "", "serviceAccountJson", serviceAccount("spacz-live", "kid-9999")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value("spacz-live"));
    }

    @Test
    void rejectsFilesThatAreNotAServiceAccountKey() throws Exception {
        save(Map.of("projectId", "spacz-app", "serviceAccountJson", "not json"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("FIREBASE_KEY_INVALID"));
        // google-services.json is a common mix-up.
        save(Map.of("projectId", "spacz-app", "serviceAccountJson", "{\"project_info\":{\"project_id\":\"spacz-app\"}}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("FIREBASE_KEY_INVALID"));
        save(Map.of()).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("FIREBASE_PROJECT_REQUIRED"));
        save(Map.of("projectId", "Not A Project!")).andExpect(status().isBadRequest());
        assertThat(repository.count()).isZero();
    }

    @Test
    void keyMustBelongToTheProject() throws Exception {
        save(Map.of("projectId", "spacz-app", "serviceAccountJson", serviceAccount("other-app", "kid-1")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("FIREBASE_PROJECT_MISMATCH"));

        save(Map.of("projectId", "spacz-app", "serviceAccountJson", serviceAccount("spacz-app", "kid-1")))
                .andExpect(status().isOk());
        // Switching project without a new key would pair the old project's key with the new project.
        save(Map.of("projectId", "spacz-new")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("FIREBASE_PROJECT_MISMATCH"));
    }

    @Test
    void warnsAboutAStrikeProjectAndPushWithoutAKey() throws Exception {
        save(Map.of("projectId", "strike-86c79"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings", hasItem(containsString("Strike"))))
                .andExpect(jsonPath("$.warnings", hasItem(containsString("no service-account key"))));
    }

    @Test
    void removingTheKeyStopsPush() throws Exception {
        mvc.perform(delete("/api/admin/firebase/service-account").header(HttpHeaders.AUTHORIZATION, ADMIN))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("FIREBASE_KEY_NOT_CONFIGURED"));
        save(Map.of("projectId", "spacz-app", "serviceAccountJson", serviceAccount("spacz-app", "kid-1")))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/admin/firebase/service-account").header(HttpHeaders.AUTHORIZATION, ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceAccountConfigured").value(false))
                .andExpect(jsonPath("$.projectId").value("spacz-app"));
        mvc.perform(get("/internal/firebase/config").header("X-Internal-Api-Key", INTERNAL_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceAccountJson").doesNotExist());
    }

    private ResultActions save(Map<String, Object> body) throws Exception {
        return mvc.perform(put("/api/admin/firebase").header(HttpHeaders.AUTHORIZATION, ADMIN)
                .contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private static Map<String, Object> settings(String projectId) {
        Map<String, Object> body = new HashMap<>();
        body.put("projectId", projectId);
        body.put("webApiKey", "AIzaSyTestKey");
        body.put("authDomain", projectId + ".firebaseapp.com");
        body.put("messagingSenderId", "1234");
        body.put("androidAppId", "1:1234:android:abcd");
        body.put("iosAppId", "1:1234:ios:abcd");
        return body;
    }

    private static String serviceAccount(String projectId, String keyId) {
        return "{\"type\":\"service_account\",\"project_id\":\"" + projectId + "\",\"private_key_id\":\"" + keyId
                + "\",\"private_key\":\"" + PRIVATE_KEY + "\",\"client_email\":\"firebase-adminsdk@" + projectId
                + ".iam.gserviceaccount.com\",\"client_id\":\"1\",\"token_uri\":\"https://oauth2.googleapis.com/token\"}";
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }
}
