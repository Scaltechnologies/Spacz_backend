package com.spacz.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.admin.client.StudyHallServiceClient;
import com.spacz.admin.entity.AuditAction;
import com.spacz.admin.security.AuthenticatedUser;
import com.spacz.admin.service.AuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Coupons live in studyhall-service, next to the bookings they discount; it validates every rule and counts
 * every use. These endpoints pass through to its /internal API and record each change in the audit log.
 */
@RestController
@RequestMapping("/api/admin/coupons")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin - Coupons", description = "Create and manage coupons, and see who used them")
public class AdminCouponController {

    private static final String BASE = "/internal/coupons";

    private final StudyHallServiceClient studyHallClient;
    private final AuditService auditService;

    /** Field rules (lengths, ranges, dates) are checked by studyhall-service, whose errors are passed on. */
    public record CouponRequest(String code, String title, String description, String discountType,
                                BigDecimal discountValue, BigDecimal maxDiscount, BigDecimal minBookingAmount,
                                Instant startsAt, Instant expiresAt, Integer totalUsageLimit, Integer perUserLimit,
                                String applicablePlan, List<Long> studyHallIds, Boolean active) {
    }

    public record ActiveRequest(@NotNull Boolean active) {
    }

    @GetMapping
    @Operation(summary = "Coupons with their usage, newest first",
            description = "state: ACTIVE | SCHEDULED | EXPIRED | EXHAUSTED | INACTIVE | ARCHIVED (omitted: all except archived)")
    public JsonNode list(@RequestParam(required = false) String q,
                         @RequestParam(required = false) String state,
                         @RequestParam(required = false) Long studyHallId,
                         @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        Map<String, Object> query = query(pageable, q);
        query.put("state", state);
        query.put("studyHallId", studyHallId);
        return studyHallClient.call(HttpMethod.GET, BASE, query, null, variables(q));
    }

    @GetMapping("/{id:\\d+}")
    @Operation(summary = "One coupon with its usage totals")
    public JsonNode get(@PathVariable Long id) {
        return studyHallClient.call(HttpMethod.GET, BASE + "/{id}", null, null, id);
    }

    @GetMapping("/redemptions")
    @Operation(summary = "Who used which coupon on which booking",
            description = "status: RESERVED | REDEEMED | RELEASED")
    public JsonNode redemptions(@RequestParam(required = false) Long couponId,
                                @RequestParam(required = false) Long userId,
                                @RequestParam(required = false) String status,
                                @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        Map<String, Object> query = query(pageable, null);
        query.put("couponId", couponId);
        query.put("userId", userId);
        query.put("status", status);
        return studyHallClient.call(HttpMethod.GET, BASE + "/redemptions", query, null);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a coupon")
    public JsonNode create(@AuthenticationPrincipal AuthenticatedUser admin, @Valid @RequestBody CouponRequest request) {
        JsonNode result = studyHallClient.call(HttpMethod.POST, BASE, null, body(request, admin));
        audit(admin, AuditAction.COUPON_CREATED, result, "Created coupon");
        return result;
    }

    @PutMapping("/{id:\\d+}")
    @Operation(summary = "Edit a coupon; bookings already made keep the discount they were given")
    public JsonNode update(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                           @Valid @RequestBody CouponRequest request) {
        JsonNode result = studyHallClient.call(HttpMethod.PUT, BASE + "/{id}", null, body(request, admin), id);
        audit(admin, AuditAction.COUPON_UPDATED, result, "Updated coupon");
        return result;
    }

    @PatchMapping("/{id:\\d+}/active")
    @Operation(summary = "Activate or deactivate")
    public JsonNode setActive(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                              @Valid @RequestBody ActiveRequest request) {
        JsonNode result = studyHallClient.call(HttpMethod.PATCH, BASE + "/{id}/active", null,
                Map.of("active", request.active(), "adminId", admin.userId()), id);
        audit(admin, request.active() ? AuditAction.COUPON_ACTIVATED : AuditAction.COUPON_DEACTIVATED, result,
                request.active() ? "Activated coupon" : "Deactivated coupon");
        return result;
    }

    @DeleteMapping("/{id:\\d+}")
    @Operation(summary = "Archive: the coupon can no longer be used; its redemption history is kept")
    public JsonNode archive(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id) {
        JsonNode result = studyHallClient.call(HttpMethod.DELETE, BASE + "/{id}", Map.of("adminId", admin.userId()), null, id);
        audit(admin, AuditAction.COUPON_ARCHIVED, result, "Archived coupon");
        return result;
    }

    private static Map<String, Object> body(CouponRequest r, AuthenticatedUser admin) {
        Map<String, Object> body = new HashMap<>();
        body.put("code", r.code());
        body.put("title", r.title());
        body.put("description", r.description());
        body.put("discountType", r.discountType());
        body.put("discountValue", r.discountValue());
        body.put("maxDiscount", r.maxDiscount());
        body.put("minBookingAmount", r.minBookingAmount());
        body.put("startsAt", r.startsAt());
        body.put("expiresAt", r.expiresAt());
        body.put("totalUsageLimit", r.totalUsageLimit());
        body.put("perUserLimit", r.perUserLimit());
        body.put("applicablePlan", r.applicablePlan());
        body.put("studyHallIds", r.studyHallIds());
        body.put("active", r.active());
        // the signed-in admin, never a value from the request
        body.put("adminId", admin.userId());
        return body;
    }

    /** page / size / sort of the caller plus its filters; empty filters are left out. */
    private static Map<String, Object> query(Pageable pageable, String q) {
        Map<String, Object> query = new HashMap<>();
        query.put("page", pageable.getPageNumber());
        query.put("size", pageable.getPageSize());
        if (q != null && !q.isBlank()) {
            // a URI variable, so that any character typed in the search box is encoded
            query.put("q", "{q}");
        }
        return query;
    }

    private static Object[] variables(String q) {
        return q == null || q.isBlank() ? new Object[0] : new Object[]{q.trim()};
    }

    private void audit(AuthenticatedUser admin, AuditAction action, JsonNode coupon, String text) {
        auditService.record(admin, action, "COUPON", coupon.path("id").asLong(), text + " " + coupon.path("code").asText());
    }
}
