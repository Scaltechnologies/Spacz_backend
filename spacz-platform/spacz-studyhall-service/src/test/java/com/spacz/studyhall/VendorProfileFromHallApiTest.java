package com.spacz.studyhall;

import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.support.ApiTestSupport;
import com.spacz.studyhall.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Details entered in the hall wizard fill the EMPTY fields of the partner profile, never overwriting any. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VendorProfileFromHallApiTest extends ApiTestSupport {

    @MockitoBean
    private UserServiceClient userServiceClient;

    @Test
    void hallDetailsFillOnlyEmptyProfileFields() throws Exception {
        long vendorId = 901;
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        // signed up with a name and phone only (as the PIN sign-up does), plus a city
        internal(post("/internal/vendors"), """
                {"vendorId":%d,"contactName":"Asha Rao","businessName":"Asha Study Hub","phone":"+919811111111","city":"Secunderabad"}"""
                .formatted(vendorId)).andExpect(status().isCreated());

        send(get("/api/vendors/me"), vendor, null)
                .andExpect(jsonPath("$.addressLine").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist());

        send(post("/api/studyhalls"), vendor, """
                {"name":"Asha Hall","addressLine":"Plot 7, MG Road","city":"Hyderabad","state":"Telangana","pincode":"500003",
                 "contactPhone":"9822222222","contactEmail":"hall@asha.test","alternatePhone":"9833333333",
                 "latitude":17.44,"longitude":78.5,"pricePerDay":120.00,"openingTime":"06:00","closingTime":"22:00"}""")
                .andExpect(status().isCreated());

        send(get("/api/vendors/me"), vendor, null)
                .andExpect(status().isOk())
                // empty before: filled from the hall
                .andExpect(jsonPath("$.addressLine").value("Plot 7, MG Road"))
                .andExpect(jsonPath("$.state").value("Telangana"))
                .andExpect(jsonPath("$.pincode").value("500003"))
                .andExpect(jsonPath("$.email").value("hall@asha.test"))
                // already set at sign-up: kept
                .andExpect(jsonPath("$.contactName").value("Asha Rao"))
                .andExpect(jsonPath("$.businessName").value("Asha Study Hub"))
                .andExpect(jsonPath("$.phone").value("+919811111111"))
                .andExpect(jsonPath("$.city").value("Secunderabad"))
                .andExpect(jsonPath("$.missingForSubmission").isEmpty());
    }
}
