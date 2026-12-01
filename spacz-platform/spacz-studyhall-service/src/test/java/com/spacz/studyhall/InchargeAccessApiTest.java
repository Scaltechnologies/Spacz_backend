package com.spacz.studyhall;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.studyhall.client.AuthServiceClient;
import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.support.ApiTestSupport;
import com.spacz.studyhall.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Incharges: owner-managed, limited to their halls / floors, never reach money routes, changes apply immediately. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InchargeAccessApiTest extends ApiTestSupport {

    private static final long OWNER = 801;
    private static final long INCHARGE_ACCOUNT = 9001;

    @MockitoBean
    private UserServiceClient userServiceClient;
    @MockitoBean
    private AuthServiceClient authServiceClient;

    private long hall(String owner, String name) throws Exception {
        return id(send(post("/api/studyhalls"), owner, """
                {"name":"%s","addressLine":"Plot 1","city":"Hyderabad","state":"Telangana","pricePerDay":100.00,
                 "openingTime":"06:00","closingTime":"22:00"}""".formatted(name)), "id");
    }

    @Test
    void inchargeIsLimitedToItsFloorAndNeverReachesMoney() throws Exception {
        String owner = TestTokens.bearer(OWNER, "VENDOR");
        approvedVendor(OWNER);
        long hallA = hall(owner, "Incharge Hall A");
        long hallB = hall(owner, "Incharge Hall B");
        JsonNode plan = json(send(post("/api/studyhalls/{id}/layout/batch", hallA), owner, """
                {"operations":[
                  {"type":"CREATE_FLOOR","ref":"f1","floor":{"floorNumber":1,"name":"First"}},
                  {"type":"CREATE_FLOOR","ref":"f2","floor":{"floorNumber":2,"name":"Second"}},
                  {"type":"CREATE_BLOCK","ref":"b1","floorRef":"f1","createBlock":{"name":"One","layoutTemplate":"s s"}},
                  {"type":"CREATE_BLOCK","ref":"b2","floorRef":"f2","createBlock":{"name":"Two","seatNumberPrefix":"B","layoutTemplate":"s s"}}
                ]}"""));
        long floor2 = plan.path("floorIds").path("f2").asLong();
        long block1 = plan.path("blockIds").path("b1").asLong();
        long block2 = plan.path("blockIds").path("b2").asLong();
        JsonNode blocks = json(send(get("/api/studyhalls/{id}/blocks", hallA), owner, null));
        long seatOnFloor1 = 0, seatOnFloor2 = 0;
        for (JsonNode b : blocks) {
            if (b.path("id").asLong() == block1) seatOnFloor1 = b.path("seats").get(0).path("id").asLong();
            if (b.path("id").asLong() == block2) seatOnFloor2 = b.path("seats").get(0).path("id").asLong();
        }

        when(authServiceClient.createIncharge(eq(OWNER), any(), any(), eq("4821")))
                .thenReturn(new AuthServiceClient.InchargeAccount(INCHARGE_ACCOUNT, "desk@hall.test", null, "ACTIVE"));
        // only the owner manages incharges; the PIN is required and must be 4 digits
        send(post("/api/vendors/me/incharges"), owner, """
                {"name":"Desk","email":"desk@hall.test","pin":"48a1","assignments":[{"studyHallId":%d}]}""".formatted(hallA))
                .andExpect(status().isBadRequest());
        long inchargeId = id(send(post("/api/vendors/me/incharges"), owner, """
                {"name":"Desk","email":"desk@hall.test","pin":"4821",
                 "assignments":[{"studyHallId":%d,"floorIds":[%d]}]}""".formatted(hallA, floor2))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assignments[0].wholeHall").value(false))
                .andExpect(jsonPath("$.assignments[0].floors[0].floorId").value(floor2)), "id");

        String incharge = TestTokens.inchargeBearer(INCHARGE_ACCOUNT, OWNER);
        send(get("/api/incharge/me"), incharge, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Desk"))
                .andExpect(jsonPath("$.assignments[0].studyHallId").value(hallA));

        // sees only its hall
        JsonNode halls = json(send(get("/api/vendors/me/studyhalls"), incharge, null));
        assertThat(halls.path("content")).hasSize(1);
        assertThat(halls.path("content").get(0).path("id").asLong()).isEqualTo(hallA);

        // money and owner-only pages: forbidden
        for (String path : new String[]{"/api/vendors/me/wallet", "/api/vendors/me/transactions/summary",
                "/api/vendors/me/withdrawals", "/api/vendors/me/payout-accounts", "/api/vendors/me", "/api/vendors/me/incharges"}) {
            send(get(path), incharge, null).andExpect(status().isForbidden());
        }
        send(post("/api/vendors/me/withdrawals"), incharge, "{\"amount\":100,\"payoutAccountId\":1}").andExpect(status().isForbidden());

        // other hall, other floor, hall-level change, deleting the hall: refused
        send(get("/api/studyhalls/{id}/bookings", hallB), incharge, null).andExpect(status().isForbidden());
        String seat = "{\"seatNumber\":\"%s\",\"seatType\":\"STANDARD\",\"status\":\"MAINTENANCE\"}";
        send(put("/api/studyhalls/{h}/seats/{s}", hallA, seatOnFloor1), incharge, seat.formatted("S1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("INCHARGE_SCOPE"));
        send(put("/api/studyhalls/{id}/operating-hours", hallA), incharge,
                "{\"days\":[{\"dayOfWeek\":\"MONDAY\",\"openTime\":\"07:00\",\"closeTime\":\"21:00\",\"closed\":false}]}")
                .andExpect(status().isForbidden());
        send(delete("/api/studyhalls/{id}", hallA), incharge, null).andExpect(status().isForbidden());

        // its own floor: block a seat, list bookings, notify students
        String seatNumber = json(send(get("/api/studyhalls/{id}/blocks", hallA), incharge, null)).findValues("seats").stream()
                .flatMap(s -> java.util.stream.StreamSupport.stream(s.spliterator(), false))
                .filter(s -> s.path("id").asLong() > 0).findFirst().get().path("seatNumber").asText();
        assertThat(seatNumber).isNotBlank();
        JsonNode seat2 = json(send(get("/api/studyhalls/{id}/blocks", hallA), owner, null)).findValues("seats").stream()
                .flatMap(s -> java.util.stream.StreamSupport.stream(s.spliterator(), false)).toList().stream()
                .filter(s -> s.path("blockId").asLong() == block2).findFirst().get();
        send(put("/api/studyhalls/{h}/seats/{s}", hallA, seatOnFloor2), incharge, seat.formatted(seat2.path("seatNumber").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("MAINTENANCE"));
        send(get("/api/studyhalls/{id}/bookings", hallA), incharge, null).andExpect(status().isOk());
        send(get("/api/vendors/me/bookings"), incharge, null).andExpect(status().isOk());
        send(get("/api/payments/pay-at-hall/pending"), incharge, null).andExpect(status().isOk());
        send(post("/api/studyhalls/{id}/announcements", hallA), incharge, "{\"title\":\"Water\",\"message\":\"No water till noon\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.recipients").value(0));

        // deactivation applies to the very next request, whatever the token says
        send(patch("/api/vendors/me/incharges/{id}/status", inchargeId), owner, "{\"status\":\"INACTIVE\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INACTIVE"));
        verify(authServiceClient).setStatus(OWNER, INCHARGE_ACCOUNT, "SUSPENDED");
        send(get("/api/incharge/me"), incharge, null)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("INCHARGE_INACTIVE"));

        // re-activated and moved to the whole hall: hall-level changes now allowed
        send(patch("/api/vendors/me/incharges/{id}/status", inchargeId), owner, "{\"status\":\"ACTIVE\"}").andExpect(status().isOk());
        when(authServiceClient.updateContact(anyLong(), anyLong(), any(), any()))
                .thenReturn(new AuthServiceClient.InchargeAccount(INCHARGE_ACCOUNT, "desk@hall.test", null, "ACTIVE"));
        send(put("/api/vendors/me/incharges/{id}", inchargeId), owner, """
                {"name":"Desk","email":"desk@hall.test","assignments":[{"studyHallId":%d}]}""".formatted(hallA))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assignments[0].wholeHall").value(true));
        send(put("/api/studyhalls/{id}/operating-hours", hallA), incharge,
                "{\"days\":[{\"dayOfWeek\":\"MONDAY\",\"openTime\":\"07:00\",\"closeTime\":\"21:00\",\"closed\":false}]}")
                .andExpect(status().isOk());
        send(put("/api/studyhalls/{h}/seats/{s}", hallA, seatOnFloor1), incharge,
                seat.formatted(json(send(get("/api/studyhalls/{id}/blocks", hallA), owner, null)).findValues("seats").stream()
                        .flatMap(s -> java.util.stream.StreamSupport.stream(s.spliterator(), false))
                        .filter(s -> s.path("blockId").asLong() == block1).findFirst().get().path("seatNumber").asText()))
                .andExpect(status().isOk());

        // another owner cannot see or change it; revoking is final
        long other = 802;
        approvedVendor(other);
        send(get("/api/vendors/me/incharges/{id}", inchargeId), TestTokens.bearer(other, "VENDOR"), null).andExpect(status().isNotFound());
        send(delete("/api/vendors/me/incharges/{id}", inchargeId), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REVOKED"));
        verify(authServiceClient).setStatus(OWNER, INCHARGE_ACCOUNT, "DISABLED");
        send(get("/api/incharge/me"), incharge, null).andExpect(status().isForbidden());
        send(patch("/api/vendors/me/incharges/{id}/status", inchargeId), owner, "{\"status\":\"ACTIVE\"}")
                .andExpect(status().isUnprocessableEntity());
    }
}
