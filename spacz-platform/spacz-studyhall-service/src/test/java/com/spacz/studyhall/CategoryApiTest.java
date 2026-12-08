package com.spacz.studyhall;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.dto.hall.CreateStudyHallRequest;
import com.spacz.studyhall.dto.seat.CreateBlockRequest;
import com.spacz.studyhall.dto.vendor.CreateVendorProfileRequest;
import com.spacz.studyhall.dto.vendor.VendorProfileRequest;
import com.spacz.studyhall.entity.StatusAction;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.security.Role;
import com.spacz.studyhall.service.SeatingService;
import com.spacz.studyhall.service.StudyHallAdminService;
import com.spacz.studyhall.service.StudyHallManagementService;
import com.spacz.studyhall.service.VendorService;
import com.spacz.studyhall.support.ApiTestSupport;
import com.spacz.studyhall.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalTime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Space categories: admin CRUD and hall tagging, the public list and GET /api/studyhalls?categoryId=.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CategoryApiTest extends ApiTestSupport {

    private static final String ADMIN = TestTokens.bearer(1, "ADMIN");
    private static final String STUDENT = TestTokens.bearer(42, "USER");

    @MockitoBean
    private UserServiceClient userServiceClient;
    @Autowired
    private VendorService vendorService;
    @Autowired
    private StudyHallManagementService hallService;
    @Autowired
    private SeatingService seatingService;
    @Autowired
    private StudyHallAdminService adminService;

    @Test
    void adminManagesCategoriesAndStudentsBrowseByThem() throws Exception {
        long live = liveHall(9101, "Quiet Library Ameerpet");
        long other = liveHall(9102, "Focus Hall Kukatpally");

        // Writes and the admin views are ADMIN only.
        send(post("/api/categories"), STUDENT, "{\"name\":\"Libraries\"}").andExpect(status().isForbidden());
        send(post("/api/categories"), null, "{\"name\":\"Libraries\"}").andExpect(status().isUnauthorized());
        send(get("/api/categories/all"), STUDENT, null).andExpect(status().isForbidden());

        // Validation and duplicates.
        send(post("/api/categories"), ADMIN, "{\"name\":\" \"}").andExpect(status().isBadRequest());
        send(post("/api/categories"), ADMIN, "{\"name\":\"X\",\"iconUrl\":\"javascript:alert(1)\"}").andExpect(status().isBadRequest());
        long libraries = id(send(post("/api/categories"), ADMIN, """
                {"name":"Libraries","iconUrl":"https://cdn.example.com/lib.png","displayOrder":2}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.hallCount").value(0)), "id");
        send(post("/api/categories"), ADMIN, "{\"name\":\"libraries\"}").andExpect(status().isConflict());
        long halls = id(send(post("/api/categories"), ADMIN, "{\"name\":\"Study Halls\",\"displayOrder\":1}")
                .andExpect(status().isCreated()), "id");
        long cafes = id(send(post("/api/categories"), ADMIN, "{\"name\":\"Study Cafes\",\"displayOrder\":3,\"active\":false}")
                .andExpect(status().isCreated()), "id");

        // Tag halls; unknown hall IDs are rejected.
        send(put("/api/categories/{id}/halls", libraries), ADMIN, "{\"hallIds\":[" + live + ",999999]}")
                .andExpect(status().isNotFound());
        send(put("/api/categories/{id}/halls", libraries), ADMIN, "{\"hallIds\":[" + live + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Quiet Library Ameerpet"));
        send(put("/api/categories/{id}/halls", halls), ADMIN, "{\"hallIds\":[" + live + "," + other + "]}")
                .andExpect(status().isOk());
        send(put("/api/categories/{id}/halls", cafes), ADMIN, "{\"hallIds\":[" + other + "]}")
                .andExpect(status().isOk());

        // Public list: active only, in display order, counting live halls. No token needed.
        send(get("/api/categories"), null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("Study Halls"))
                .andExpect(jsonPath("$[0].hallCount").value(2))
                .andExpect(jsonPath("$[1].name").value("Libraries"))
                .andExpect(jsonPath("$[1].iconUrl").value("https://cdn.example.com/lib.png"));
        send(get("/api/categories/all"), ADMIN, null).andExpect(jsonPath("$.length()").value(3));

        // Search by category; an inactive category matches nothing.
        send(get("/api/studyhalls").param("categoryId", String.valueOf(libraries)), null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(live));
        send(get("/api/studyhalls").param("categoryId", String.valueOf(halls)), null, null)
                .andExpect(jsonPath("$.totalElements").value(2));
        send(get("/api/studyhalls").param("categoryId", String.valueOf(cafes)), null, null)
                .andExpect(jsonPath("$.totalElements").value(0));

        // Update, then delete: the halls stay.
        send(put("/api/categories/{id}", libraries), ADMIN, "{\"name\":\"Study Halls\"}").andExpect(status().isConflict());
        send(put("/api/categories/{id}", libraries), ADMIN, "{\"name\":\"Public Libraries\",\"active\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.hallCount").value(1));
        send(delete("/api/categories/{id}", halls), STUDENT, null).andExpect(status().isForbidden());
        send(delete("/api/categories/{id}", halls), ADMIN, null).andExpect(status().isNoContent());
        send(get("/api/categories/{id}/halls", halls), ADMIN, null).andExpect(status().isNotFound());
        JsonNode all = json(send(get("/api/categories/all"), ADMIN, null));
        org.assertj.core.api.Assertions.assertThat(all.size()).isEqualTo(2);
        send(get("/api/studyhalls/{id}", live), null, null).andExpect(status().isOk());
    }

    private long liveHall(long vendorId, String name) {
        AuthenticatedUser vendor = new AuthenticatedUser(vendorId, "v" + vendorId + "@test.local", Role.VENDOR);
        vendorService.createFromRegistration(new CreateVendorProfileRequest(vendorId, vendor.email(), null, null, null, null));
        vendorService.updateMine(vendor, new VendorProfileRequest("Owner " + vendorId, "Owner", "+919999999999", null,
                "Road", "Hyderabad", null, null, null, null, null, null, null, null));
        vendorService.submit(vendor);
        vendorService.applyAction(vendorId, StatusAction.APPROVE, null);
        long hallId = hallService.create(vendor, new CreateStudyHallRequest(name, null, "Road", "Hyderabad",
                "Telangana", null, null, null, null, null, new BigDecimal("120.00"), null, null,
                LocalTime.of(6, 0), LocalTime.of(22, 0))).id();
        seatingService.createBlock(vendorId, hallId, new CreateBlockRequest("Solo", 1, 1, null, null, null, null, null,
                null, null, null));
        hallService.submitForApproval(vendor, hallId);
        adminService.applyAction(hallId, StatusAction.APPROVE, null);
        return hallId;
    }
}
