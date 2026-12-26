package com.spacz.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.admin.support.TestTokens;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The admin coupon and refund API over a real HTTP call to a stand-in studyhall-service: what is sent (with the
 * signed-in admin's id), what is audited, errors passed through, and nobody but an ADMIN gets in.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CouponRefundAdminApiTest {

    private static final String ADMIN = TestTokens.bearer(41, "ADMIN");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Call> CALLS = new CopyOnWriteArrayList<>();
    private static final HttpServer STUDYHALL = start();
    private static volatile int nextStatus = 200;
    private static volatile String nextBody = "{}";

    private record Call(String method, String path, String rawQuery, JsonNode body) {
    }

    @Autowired
    private MockMvc mvc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spacz.clients.studyhall-service-url", () -> "http://127.0.0.1:" + STUDYHALL.getAddress().getPort());
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                byte[] in = exchange.getRequestBody().readAllBytes();
                CALLS.add(new Call(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestURI().getRawQuery(), in.length == 0 ? null : JSON.readTree(in)));
                byte[] out = nextBody.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(nextStatus, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        STUDYHALL.stop(0);
    }

    @BeforeEach
    void reset() {
        CALLS.clear();
        nextStatus = 200;
        nextBody = "{}";
    }

    @Test
    void onlyAdminsReachCouponsAndRefunds() throws Exception {
        for (String path : List.of("/api/admin/coupons", "/api/admin/coupons/redemptions", "/api/admin/refunds",
                "/api/admin/refunds/summary", "/api/admin/refunds/1")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(5, "USER"))).andExpect(status().isForbidden());
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(6, "VENDOR"))).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/admin/refunds/1/approve").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(6, "VENDOR")))
                .andExpect(status().isForbidden());
        assertThat(CALLS).isEmpty();
    }

    @Test
    void couponChangesCarryTheSignedInAdminAndAreAudited() throws Exception {
        nextStatus = 201;
        nextBody = "{\"id\":901,\"code\":\"EXAM20\"}";
        send(post("/api/admin/coupons"), "{\"code\":\"EXAM20\",\"title\":\"Exam\",\"discountType\":\"PERCENTAGE\",\"discountValue\":20.5,"
                + "\"startsAt\":\"2030-01-01T00:00:00Z\",\"expiresAt\":\"2030-02-01T00:00:00Z\",\"studyHallIds\":[3],\"adminId\":999}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value("EXAM20"));
        Call created = last();
        assertThat(created.method() + " " + created.path()).isEqualTo("POST /internal/coupons");
        assertThat(created.body().path("adminId").asLong()).isEqualTo(41);
        assertThat(created.body().path("discountValue").decimalValue()).isEqualByComparingTo("20.5");
        assertThat(created.body().path("startsAt").asText()).isEqualTo("2030-01-01T00:00:00Z");
        assertThat(created.body().path("studyHallIds").get(0).asLong()).isEqualTo(3);

        nextStatus = 200;
        send(patch("/api/admin/coupons/901/active"), "{\"active\":false}").andExpect(status().isOk());
        assertThat(last().body().path("active").asBoolean(true)).isFalse();
        send(patch("/api/admin/coupons/901/active"), "{}").andExpect(status().isBadRequest());
        mvc.perform(delete("/api/admin/coupons/901").header(HttpHeaders.AUTHORIZATION, ADMIN)).andExpect(status().isOk());
        assertThat(last().rawQuery()).isEqualTo("adminId=41");

        for (String action : List.of("COUPON_CREATED", "COUPON_DEACTIVATED", "COUPON_ARCHIVED")) {
            audited(action, 901);
        }
    }

    @Test
    void searchTextIsEncodedAndFiltersArePassedOn() throws Exception {
        nextBody = "{\"content\":[]}";
        mvc.perform(get("/api/admin/refunds").param("q", "A&status=FAILED {x}").param("status", "REQUESTED").param("page", "2")
                .header(HttpHeaders.AUTHORIZATION, ADMIN)).andExpect(status().isOk());
        assertThat(last().path()).isEqualTo("/internal/refunds");
        assertThat(last().rawQuery().split("&")).containsExactlyInAnyOrder(
                "q=A%26status%3DFAILED%20%7Bx%7D", "status=REQUESTED", "page=2", "size=20");
        mvc.perform(get("/api/admin/coupons").param("state", "EXPIRED").header(HttpHeaders.AUTHORIZATION, ADMIN))
                .andExpect(status().isOk());
        assertThat(last().rawQuery()).contains("state=EXPIRED");
    }

    @Test
    void refundDecisionsAreForwardedAndAudited() throws Exception {
        nextBody = "{\"id\":77,\"refundReference\":\"RFD-77\",\"amount\":150.00,\"bookingReference\":\"BK-1\"}";
        send(post("/api/admin/refunds/77/approve"), "{\"amount\":150.00,\"note\":\"ok\"}").andExpect(status().isOk());
        assertThat(last().path()).isEqualTo("/internal/refunds/77/approve");
        assertThat(last().body().path("adminId").asLong()).isEqualTo(41);
        send(post("/api/admin/refunds/77/approve"), "{\"amount\":-1}").andExpect(status().isBadRequest());
        send(post("/api/admin/refunds/77/approve"), "{}").andExpect(status().isBadRequest());
        send(post("/api/admin/refunds/77/reject"), "{\"reason\":\" \"}").andExpect(status().isBadRequest());
        send(post("/api/admin/refunds/77/reject"), "{\"reason\":\"Used the seat\"}").andExpect(status().isOk());
        send(post("/api/admin/refunds/77/retry"), "").andExpect(status().isOk());
        nextStatus = 201;
        send(post("/api/admin/refunds"), "{\"bookingId\":5,\"amount\":10,\"reason\":\"Goodwill\"}").andExpect(status().isCreated());
        assertThat(last().body().path("bookingId").asLong()).isEqualTo(5);
        for (String action : List.of("REFUND_APPROVED", "REFUND_REJECTED", "REFUND_RETRIED", "REFUND_INITIATED")) {
            audited(action, 77);
        }
    }

    @Test
    void refundRulesAreValidatedForwardedAndAuditedAndExceptionsAreExplicit() throws Exception {
        String rules = "{\"studentCancellationEnabled\":true,\"cancelMinNoticeHours\":24,\"refundRequestsEnabled\":true,"
                + "\"refundMinNoticeHours\":%s,\"refundRequestWindowDays\":%s}";
        mvc.perform(put("/api/admin/refunds/policy").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(5, "USER"))
                .contentType(MediaType.APPLICATION_JSON).content(rules.formatted("48", "7"))).andExpect(status().isForbidden());
        send(put("/api/admin/refunds/policy"), rules.formatted("-1", "7")).andExpect(status().isBadRequest());
        send(put("/api/admin/refunds/policy"), rules.formatted("48", "0")).andExpect(status().isBadRequest());
        send(put("/api/admin/refunds/policy"), "{}").andExpect(status().isBadRequest());
        assertThat(CALLS).isEmpty();

        send(put("/api/admin/refunds/policy"), rules.formatted("48", "null")).andExpect(status().isOk());
        assertThat(last().method() + " " + last().path()).isEqualTo("PUT /internal/refunds/policy");
        assertThat(last().body().path("adminId").asLong()).isEqualTo(41);
        assertThat(last().body().path("refundRequestWindowDays").isNull()).isTrue();
        mvc.perform(get("/api/admin/audit-logs").param("action", "REFUND_POLICY_UPDATED").header(HttpHeaders.AUTHORIZATION, ADMIN))
                .andExpect(jsonPath("$.content[0].actorUserId").value(41))
                .andExpect(jsonPath("$.content[0].description").value(org.hamcrest.Matchers.containsString("cancelled at least 48 h")));

        nextStatus = 201;
        nextBody = "{\"id\":79,\"refundReference\":\"RFD-79\",\"amount\":10,\"bookingReference\":\"BK-9\"}";
        send(post("/api/admin/refunds"), "{\"bookingId\":5,\"amount\":10,\"reason\":\"Goodwill\"}").andExpect(status().isCreated());
        assertThat(last().body().path("outsideRules").asBoolean(true)).isFalse();
        send(post("/api/admin/refunds"), "{\"bookingId\":5,\"amount\":10,\"reason\":\"Goodwill\",\"outsideRules\":true}").andExpect(status().isCreated());
        assertThat(last().body().path("outsideRules").asBoolean()).isTrue();
    }

    @Test
    void combiningCouponsWithAnOfferIsOffUntilAnAdminAllowsIt() throws Exception {
        String offer = "{\"title\":\"Welcome\",\"discountType\":\"FLAT\",\"discountValue\":30,\"startAt\":\"2026-01-01T00:00:00Z\","
                + "\"endAt\":\"2036-01-01T00:00:00Z\"}";
        String created = send(post("/api/admin/offers"), offer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.couponStackingAllowed").value(false)).andReturn().getResponse().getContentAsString();
        long id = JSON.readTree(created).path("id").asLong();
        String path = "/api/admin/offers/" + id + "/coupon-stacking";
        mvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(6, "VENDOR")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"allowed\":true}")).andExpect(status().isForbidden());
        send(patch(path), "{}").andExpect(status().isBadRequest());
        send(patch(path), "{\"allowed\":true}").andExpect(status().isOk()).andExpect(jsonPath("$.couponStackingAllowed").value(true));
        // An older client that does not know the setting must not reset it.
        send(put("/api/admin/offers/" + id), offer).andExpect(jsonPath("$.couponStackingAllowed").value(true));
        send(put("/api/admin/offers/" + id), offer.replace("{", "{\"couponStackingAllowed\":false,")).andExpect(jsonPath("$.couponStackingAllowed").value(false));
        mvc.perform(delete("/api/admin/offers/" + id).header(HttpHeaders.AUTHORIZATION, ADMIN)).andExpect(status().isNoContent());
        audited("OFFER_UPDATED", id);
    }

    @Test
    void refusalsArePassedThroughAndNotAudited() throws Exception {
        nextStatus = 409;
        nextBody = "{\"status\":409,\"error\":\"INVALID_REFUND_STATUS\",\"message\":\"This refund was already decided\"}";
        send(post("/api/admin/refunds/78/approve"), "{\"amount\":5}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_REFUND_STATUS"));
        mvc.perform(get("/api/admin/audit-logs").param("action", "REFUND_APPROVED").param("entityId", "78")
                .header(HttpHeaders.AUTHORIZATION, ADMIN)).andExpect(jsonPath("$.content.length()").value(0));
    }

    private org.springframework.test.web.servlet.ResultActions send(MockHttpServletRequestBuilder request, String body)
            throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, ADMIN).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static Call last() {
        return CALLS.get(CALLS.size() - 1);
    }

    private void audited(String action, long entityId) throws Exception {
        mvc.perform(get("/api/admin/audit-logs").param("action", action).param("entityId", String.valueOf(entityId))
                        .header(HttpHeaders.AUTHORIZATION, ADMIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].actorUserId").value(41));
    }
}
