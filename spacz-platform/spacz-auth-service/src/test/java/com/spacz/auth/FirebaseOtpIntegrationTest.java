package com.spacz.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.auth.client.AdminServiceClient;
import com.spacz.auth.client.StudyHallServiceClient;
import com.spacz.auth.client.UserServiceClient;
import com.spacz.auth.client.dto.CreateVendorProfileRequest;
import com.spacz.auth.service.firebase.FirebaseConfigClient;
import com.spacz.auth.service.firebase.FirebaseSettings;
import com.spacz.auth.service.firebase.FirebaseTokenVerifier;
import com.spacz.auth.service.impl.InvalidCredentialsException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Firebase Phone Auth: OTP login/sign-up, Forgot PIN and the public client config. Token verification
 * itself is covered by GoogleFirebaseTokenVerifierTest; here the verifier is stubbed with token → phone.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FirebaseOtpIntegrationTest {

    private static final AtomicLong PHONES = new AtomicLong(9_733_000_000L);
    private static final String INTERNAL_KEY = "test-internal-api-key-0123456789";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private FirebaseTokenVerifier firebaseTokenVerifier;
    @MockitoBean
    private FirebaseConfigClient firebaseConfigClient;
    @MockitoBean
    private UserServiceClient userServiceClient;
    @MockitoBean
    private StudyHallServiceClient studyHallServiceClient;
    @MockitoBean
    private AdminServiceClient adminServiceClient;

    @BeforeEach
    void firebaseConfigured() {
        when(firebaseConfigClient.current()).thenReturn(new FirebaseSettings("spacz-app", true, "AIzaWebKey",
                "spacz-app.firebaseapp.com", null, "1234", "1:1234:web:ab", "1:1234:android:ab", null, "vapid-key"));
    }

    // ---- client config ----

    @Test
    void clientConfigIsPublicAndHasNoSecrets() throws Exception {
        mvc.perform(get("/api/auth/firebase/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phoneAuthEnabled").value(true))
                .andExpect(jsonPath("$.projectId").value("spacz-app"))
                .andExpect(jsonPath("$.apiKey").value("AIzaWebKey"))
                .andExpect(jsonPath("$.androidAppId").value("1:1234:android:ab"))
                .andExpect(jsonPath("$.vapidKey").value("vapid-key"))
                .andExpect(jsonPath("$.iosAppId").doesNotExist())
                .andExpect(content().string(not(containsString("private"))));

        when(firebaseConfigClient.current()).thenReturn(null);
        mvc.perform(get("/api/auth/firebase/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phoneAuthEnabled").value(false));
    }

    // ---- OTP login / sign-up ----

    @Test
    void newVendorRegistersWithFirebaseAndLogsInAgainLater() throws Exception {
        String phone = phone();
        when(firebaseTokenVerifier.verifyPhone("vendor-token")).thenReturn("+91" + phone);

        // A first-time number without a role: register prompt, nothing created.
        firebase("vendor-token", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("REGISTRATION_REQUIRED"));

        firebase("vendor-token", "\"role\":\"VENDOR\",\"businessName\":\"Focus Hall\",\"contactName\":\"Ravi\"")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("VENDOR"))
                .andExpect(jsonPath("$.user.phone").value("+91" + phone))
                .andExpect(jsonPath("$.accessToken").isNotEmpty());
        ArgumentCaptor<CreateVendorProfileRequest> vendor = ArgumentCaptor.forClass(CreateVendorProfileRequest.class);
        verify(studyHallServiceClient).createVendorProfile(vendor.capture());
        assertThat(vendor.getValue().businessName()).isEqualTo("Focus Hall");
        assertThat(vendor.getValue().phone()).isEqualTo("+91" + phone);

        // Next login: the existing account is found, no second profile is created.
        firebase("vendor-token", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("VENDOR"));
        verify(studyHallServiceClient, times(1)).createVendorProfile(vendor.capture());
    }

    @Test
    void invalidFirebaseTokenIsRejected() throws Exception {
        when(firebaseTokenVerifier.verifyPhone("bad")).thenThrow(new InvalidCredentialsException("invalid"));
        firebase("bad", "\"role\":\"VENDOR\"").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("INVALID_CREDENTIALS"));
        mvc.perform(post("/api/auth/otp/firebase").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void adminCannotRegisterWithFirebase() throws Exception {
        when(firebaseTokenVerifier.verifyPhone("admin-token")).thenReturn("+91" + phone());
        firebase("admin-token", "\"role\":\"ADMIN\"").andExpect(status().isForbidden());
    }

    // ---- forgot PIN ----

    @Test
    void forgotPinSetsANewPinClearsTheLockoutAndSignsOutOtherSessions() throws Exception {
        String phone = phone();
        JsonNode registered = json(mvc.perform(post("/api/auth/pin/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"USER\",\"name\":\"Asha Rao\",\"phone\":\"" + phone + "\",\"pin\":\"1111\"}"))
                .andExpect(status().isCreated()));
        String oldRefresh = registered.path("refreshToken").asText();

        // Forgotten: five wrong PINs lock the account.
        for (int i = 0; i < 5; i++) {
            pinLogin(phone, "9999").andExpect(status().isUnauthorized());
        }
        pinLogin(phone, "1111").andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("ACCOUNT_LOCKED"));

        when(firebaseTokenVerifier.verifyPhone("otp-token")).thenReturn("+91" + phone);
        forgotPin("otp-token", "2222", "USER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty());

        pinLogin(phone, "2222").andExpect(status().isOk());       // new PIN works, lockout cleared
        pinLogin(phone, "1111").andExpect(status().isUnauthorized()); // old PIN no longer does
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + oldRefresh + "\"}"))
                .andExpect(status().isUnauthorized());               // the session from before is signed out
    }

    @Test
    void forgotPinWorksForPartnersAndChecksTheAppsAccountType() throws Exception {
        String phone = phone();
        mvc.perform(post("/api/auth/pin/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"VENDOR\",\"name\":\"Ravi\",\"phone\":\"" + phone + "\",\"pin\":\"1234\"}"))
                .andExpect(status().isCreated());
        when(firebaseTokenVerifier.verifyPhone("partner-token")).thenReturn("+91" + phone);

        // The student app must not reset a partner's PIN.
        forgotPin("partner-token", "5678", "USER").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value(containsString("student account")));
        pinLogin(phone, "1234").andExpect(status().isOk());

        forgotPin("partner-token", "5678", "VENDOR").andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("VENDOR"));
        pinLogin(phone, "5678").andExpect(status().isOk());
    }

    @Test
    void forgotPinForAnUnknownNumberSaysSignUp() throws Exception {
        when(firebaseTokenVerifier.verifyPhone("stranger")).thenReturn("+91" + phone());
        forgotPin("stranger", "1234", null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void inchargePinsAreResetByTheOwner() throws Exception {
        String ownerPhone = phone();
        JsonNode owner = json(mvc.perform(post("/api/auth/pin/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"VENDOR\",\"name\":\"Owner\",\"phone\":\"" + ownerPhone + "\",\"pin\":\"1234\"}"))
                .andExpect(status().isCreated()));
        String inchargePhone = phone();
        mvc.perform(post("/internal/owners/" + owner.path("user").path("id").asLong() + "/incharges")
                        .header("X-Internal-Api-Key", INTERNAL_KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + inchargePhone + "\",\"pin\":\"4321\"}"))
                .andExpect(status().isCreated());
        when(firebaseTokenVerifier.verifyPhone("incharge-token")).thenReturn("+91" + inchargePhone);

        forgotPin("incharge-token", "1111", null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("PIN_RESET_BY_OWNER"));
        pinLogin(inchargePhone, "4321").andExpect(status().isOk());
    }

    @Test
    void forgotPinValidatesTheNewPinAndTheToken() throws Exception {
        forgotPin("token", "12", null).andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/pin/forgot").contentType(MediaType.APPLICATION_JSON).content("{\"newPin\":\"1234\"}"))
                .andExpect(status().isBadRequest());
        when(firebaseTokenVerifier.verifyPhone("expired")).thenThrow(new InvalidCredentialsException("expired"));
        forgotPin("expired", "1234", null).andExpect(status().isUnauthorized());
    }

    private ResultActions firebase(String token, String extra) throws Exception {
        String body = "{\"idToken\":\"" + token + "\"" + (extra == null ? "" : "," + extra) + "}";
        return mvc.perform(post("/api/auth/otp/firebase").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions forgotPin(String token, String newPin, String accountType) throws Exception {
        String body = "{\"idToken\":\"" + token + "\",\"newPin\":\"" + newPin + "\""
                + (accountType == null ? "" : ",\"accountType\":\"" + accountType + "\"") + "}";
        return mvc.perform(post("/api/auth/pin/forgot").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions pinLogin(String phone, String pin) throws Exception {
        return mvc.perform(post("/api/auth/pin/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"" + phone + "\",\"pin\":\"" + pin + "\"}"));
    }

    private JsonNode json(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static String phone() {
        return String.valueOf(PHONES.incrementAndGet());
    }
}
