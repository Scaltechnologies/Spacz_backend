package com.spacz.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.admin.client.AuthServiceClient;
import com.spacz.admin.client.StudyHallServiceClient;
import com.spacz.admin.config.OpenApiConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

/**
 * Revenue, analytics and report data for the Admin dashboard and the Insights pages. All figures come from
 * studyhall-service (ledger, bookings, halls) and auth-service (accounts); nothing is computed from samples.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Tag(name = "Admin - Insights", description = "Today's revenue, analytics and reports")
public class AdminInsightsController {

    private final StudyHallServiceClient studyHallClient;
    private final AuthServiceClient authClient;
    private final Clock clock;

    @Value("${spacz.business-zone:Asia/Kolkata}")
    private String businessZone;

    @GetMapping("/dashboard/revenue-today")
    @Operation(summary = "Today's revenue (business day): payments received - refunds, and SPACZ earnings")
    public JsonNode revenueToday() {
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(businessZone)));
        return insight("revenue", today, today);
    }

    @GetMapping("/insights/revenue")
    @Operation(summary = "Revenue per day in [from, to] (at most a year)")
    public JsonNode revenue(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return insight("revenue", from, to);
    }

    @GetMapping("/insights/bookings")
    @Operation(summary = "Bookings created in [from, to]: per day, per status, per plan")
    public JsonNode bookings(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return insight("bookings", from, to);
    }

    @GetMapping("/insights/halls")
    @Operation(summary = "Study hall performance in [from, to]: bookings, revenue, occupancy today, commission")
    public JsonNode halls(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return insight("halls", from, to);
    }

    @GetMapping("/insights/signups")
    @Operation(summary = "Student and vendor sign-ups per day in [from, to]")
    public JsonNode signups(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return authClient.signups(from, to);
    }

    private JsonNode insight(String kind, LocalDate from, LocalDate to) {
        Map<String, Object> query = new HashMap<>();
        query.put("from", from);
        query.put("to", to);
        return studyHallClient.call(HttpMethod.GET, "/internal/insights/" + kind, query, null);
    }
}
