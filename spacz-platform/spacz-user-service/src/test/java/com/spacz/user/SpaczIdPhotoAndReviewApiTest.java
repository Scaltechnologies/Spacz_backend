package com.spacz.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.user.client.StudyHallServiceClient;
import com.spacz.user.support.SpaczIds;
import com.spacz.user.support.TestTokens;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * SPACZ ID assignment and partner lookup, profile photos, and admin review of ID proofs (H2, real security).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SpaczIdPhotoAndReviewApiTest {

    private static final AtomicLong IDS = new AtomicLong(5_000);
    private static final String KEY = "X-Internal-Api-Key";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13};

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @MockitoBean
    private StudyHallServiceClient studyHallClient;

    @Test
    void spaczIdsAreUniqueWellFormedAndNormalised() {
        Set<String> seen = new HashSet<>();
        for (long id = 1; id <= 20_000; id++) {
            String code = SpaczIds.of(id);
            assertThat(code).matches("SPZ[0-9A-HJKMNP-TV-Z]{7}");
            assertThat(seen.add(code)).as("duplicate for %d", id).isTrue();
        }
        String code = SpaczIds.of(42);
        String sloppy = " " + code.substring(0, 5).toLowerCase() + "-" + code.substring(5) + " ";
        assertThat(SpaczIds.normalize(sloppy)).isEqualTo(code);
        assertThat(SpaczIds.normalize("9876543210")).isNull();
        assertThat(SpaczIds.normalize("SPZ12345U7")).isNull(); // U is not in the alphabet
    }

    @Test
    void everyProfileGetsAPermanentSpaczIdThatPartnersCanLookUp() throws Exception {
        long userId = createProfile("Asha", "+919812343210");
        String auth = TestTokens.bearer(userId, "USER");
        String spaczId = me(auth).get("spaczId").asText();
        assertThat(spaczId).startsWith("SPZ").hasSize(10);

        // Editing the profile never changes it.
        mvc.perform(put("/api/users/me").header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Asha\",\"lastName\":\"Reddy\",\"phone\":\"+919812343210\",\"city\":\"Hyderabad\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.spaczId").value(spaczId));

        // A partner sees a minimal card only.
        mvc.perform(get("/api/users/lookup").param("spaczId", spaczId.toLowerCase())
                        .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(900, "VENDOR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.displayName").value("Asha R."))
                .andExpect(jsonPath("$.city").value("Hyderabad"))
                .andExpect(jsonPath("$.phoneLast4").value("3210"))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.phone").doesNotExist());
        mvc.perform(get("/api/users/lookup").param("spaczId", spaczId)
                        .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(901, "INCHARGE")))
                .andExpect(status().isOk());

        // Students cannot look others up; bad and unknown IDs are explained.
        mvc.perform(get("/api/users/lookup").param("spaczId", spaczId).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/users/lookup").param("spaczId", "9812343210")
                        .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(900, "VENDOR")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_SPACZ_ID"));
        mvc.perform(get("/api/users/lookup").param("spaczId", "SPZ0000000")
                        .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(900, "VENDOR")))
                .andExpect(status().isNotFound());

        // Other services get it in the summary.
        mvc.perform(get("/internal/users").param("ids", String.valueOf(userId)).header(KEY, TestTokens.INTERNAL_KEY))
                .andExpect(jsonPath("$[0].spaczId").value(spaczId));

        // Service-to-service lookup by SPACZ ID (membership transfer recipients): internal key only.
        mvc.perform(get("/internal/users/by-spacz-id").param("spaczId", " " + spaczId.toLowerCase() + " ")
                        .header(KEY, TestTokens.INTERNAL_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.spaczId").value(spaczId));
        mvc.perform(get("/internal/users/by-spacz-id").param("spaczId", spaczId)
                        .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(900, "VENDOR")))
                .andExpect(status().is4xxClientError());
        mvc.perform(get("/internal/users/by-spacz-id").param("spaczId", "not-an-id").header(KEY, TestTokens.INTERNAL_KEY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_SPACZ_ID"));
        mvc.perform(get("/internal/users/by-spacz-id").param("spaczId", "SPZ0000000").header(KEY, TestTokens.INTERNAL_KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void deletedAccountsCannotBeFoundBySpaczIdInternally() throws Exception {
        long userId = createProfile("Gone", "+919812340000");
        String spaczId = com.fasterxml.jackson.databind.json.JsonMapper.builder().build().readTree(
                mvc.perform(get("/internal/users").param("ids", String.valueOf(userId)).header(KEY, TestTokens.INTERNAL_KEY))
                        .andReturn().getResponse().getContentAsString()).get(0).path("spaczId").asText();
        mvc.perform(get("/internal/users/by-spacz-id").param("spaczId", spaczId).header(KEY, TestTokens.INTERNAL_KEY))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/internal/users/{id}", userId)
                .header(KEY, TestTokens.INTERNAL_KEY)).andExpect(status().isNoContent());
        mvc.perform(get("/internal/users/by-spacz-id").param("spaczId", spaczId).header(KEY, TestTokens.INTERNAL_KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void profilePhotoCanBeUploadedReplacedServedPubliclyAndRemoved() throws Exception {
        long userId = createProfile("Ravi", null);
        String auth = TestTokens.bearer(userId, "USER");

        String first = uploadPhoto(auth).get("profileImageUrl").asText();
        assertThat(first).contains("/api/users/media/avatars/" + userId + "/").endsWith(".png");
        String firstPath = first.substring(first.indexOf("/api/users/media/"));
        mvc.perform(get(firstPath)).andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getContentType()).isEqualTo("image/png"));

        // A profile update that echoes the URL back keeps the photo.
        mvc.perform(put("/api/users/me").header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Ravi\",\"profileImageUrl\":\"" + first + "\"}"))
                .andExpect(jsonPath("$.profileImageUrl").value(first));

        // Replacing it retires the old URL.
        String second = uploadPhoto(auth).get("profileImageUrl").asText();
        assertThat(second).isNotEqualTo(first);
        mvc.perform(get(firstPath)).andExpect(status().isNotFound());

        // Not an image -> rejected.
        mvc.perform(multipart(HttpMethod.PUT, "/api/users/me/photo")
                        .file(new MockMultipartFile("file", "x.png", "image/png", "not an image".getBytes()))
                        .header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_FILE_TYPE"));

        mvc.perform(delete("/api/users/me/photo").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").doesNotExist());
        mvc.perform(get(second.substring(second.indexOf("/api/users/media/")))).andExpect(status().isNotFound());
        // Paths outside the avatar pattern are never served (no reaching private documents).
        mvc.perform(get("/api/users/media/avatars/" + userId + "/..%2Faadhaar_front.png")).andExpect(status().is4xxClientError());
    }

    @Test
    void adminsReviewIdProofsThroughTheInternalApiAndTheStudentSeesTheOutcome() throws Exception {
        long userId = createProfile("Kiran", null);
        String auth = TestTokens.bearer(userId, "USER");
        mvc.perform(multipart(HttpMethod.PUT, "/api/users/me/documents/PAN_CARD")
                        .file(new MockMultipartFile("file", "pan.png", "image/png", PNG))
                        .header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verificationStatus").value("PENDING"));

        String base = "/internal/users/" + userId + "/documents";
        mvc.perform(get(base).header(KEY, TestTokens.INTERNAL_KEY))
                .andExpect(jsonPath("$[0].documentType").value("PAN_CARD"));
        mvc.perform(get(base + "/PAN_CARD/file").header(KEY, TestTokens.INTERNAL_KEY)).andExpect(status().isOk());
        mvc.perform(get(base + "/PAN_CARD/file")).andExpect(status().isUnauthorized());

        mvc.perform(put(base + "/PAN_CARD/review").header(KEY, TestTokens.INTERNAL_KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(base + "/PAN_CARD/review").header(KEY, TestTokens.INTERNAL_KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\",\"note\":\"Photo is blurred\",\"reviewerId\":1}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/users/me/documents").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(jsonPath("$[0].verificationStatus").value("REJECTED"))
                .andExpect(jsonPath("$[0].reviewNote").value("Photo is blurred"));

        // Re-uploading clears the decision.
        mvc.perform(multipart(HttpMethod.PUT, "/api/users/me/documents/PAN_CARD")
                        .file(new MockMultipartFile("file", "pan.png", "image/png", PNG))
                        .header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(jsonPath("$.verificationStatus").value("PENDING"))
                .andExpect(jsonPath("$.reviewNote").doesNotExist());
    }

    private JsonNode uploadPhoto(String auth) throws Exception {
        String body = mvc.perform(multipart(HttpMethod.PUT, "/api/users/me/photo")
                        .file(new MockMultipartFile("file", "me.png", "image/png", PNG))
                        .header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private JsonNode me(String auth) throws Exception {
        return json.readTree(mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private long createProfile(String firstName, String phone) throws Exception {
        long userId = IDS.incrementAndGet();
        mvc.perform(post("/internal/users").header(KEY, TestTokens.INTERNAL_KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId + ",\"firstName\":\"" + firstName + "\""
                                + (phone == null ? "" : ",\"phone\":\"" + phone + "\"") + "}"))
                .andExpect(status().isCreated());
        return userId;
    }
}
