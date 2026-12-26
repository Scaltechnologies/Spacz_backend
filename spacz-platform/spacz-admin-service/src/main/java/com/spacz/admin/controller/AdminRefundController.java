package com.spacz.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.admin.client.StudyHallServiceClient;
import com.spacz.admin.entity.AuditAction;
import com.spacz.admin.security.AuthenticatedUser;
import com.spacz.admin.service.AuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * Refund decisions. studyhall-service owns eligibility, amounts and the call to the payment gateway: approving
 * only queues a refund, and it becomes SUCCESSFUL when the gateway says so. Every decision is audited here with the
 * admin who took it, and in the refund's own history.
 */
@RestController
@RequestMapping("/api/admin/refunds")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin - Refunds", description = "Review, approve, reject, start and retry refunds")
public class AdminRefundController {

    private static final String BASE = "/internal/refunds";

    private final StudyHallServiceClient studyHallClient;
    private final AuditService auditService;

    /** The amount is always the admin's explicit decision, up to what was paid. */
    public record ApproveRequest(@NotNull @Positive BigDecimal amount, @Size(max = 500) String note) {
    }

    public record RejectRequest(@NotBlank @Size(max = 500) String reason) {
    }

    public record InitiateRequest(@NotNull Long bookingId, @NotNull @Positive BigDecimal amount,
                                  @NotBlank @Size(max = 500) String reason, boolean outsideRules) {
    }

    /** The complete rules; refundRequestWindowDays null = no limit. */
    public record PolicyRequest(@NotNull Boolean studentCancellationEnabled,
                                @NotNull @Min(0) @Max(2160) Integer cancelMinNoticeHours,
                                @NotNull Boolean refundRequestsEnabled,
                                @NotNull @Min(0) @Max(2160) Integer refundMinNoticeHours,
                                @Min(1) @Max(365) Integer refundRequestWindowDays) {
    }

    @GetMapping
    @Operation(summary = "Refunds, newest first",
            description = "status: REQUESTED | PENDING | PROCESSING | SUCCESSFUL | FAILED | REJECTED. "
                    + "q matches refund, booking and gateway references")
    public JsonNode list(@RequestParam(required = false) String q,
                         @RequestParam(required = false) String status,
                         @RequestParam(required = false) String source,
                         @RequestParam(required = false) Long studyHallId,
                         @RequestParam(required = false) Long vendorId,
                         @RequestParam(required = false) Long userId,
                         @RequestParam(required = false) Long bookingId,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                         @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        Map<String, Object> query = query(pageable, q);
        query.put("status", status);
        query.put("source", source);
        query.put("studyHallId", studyHallId);
        query.put("vendorId", vendorId);
        query.put("userId", userId);
        query.put("bookingId", bookingId);
        query.put("from", from);
        query.put("to", to);
        return studyHallClient.call(HttpMethod.GET, BASE, query, null, variables(q));
    }

    @GetMapping("/summary")
    @Operation(summary = "Count and amount per status, and whether gateway refunds are switched on")
    public JsonNode summary() {
        return studyHallClient.call(HttpMethod.GET, BASE + "/summary", null, null);
    }

    @GetMapping("/eligibility")
    @Operation(summary = "Whether a booking can be refunded, up to how much, and why not")
    public JsonNode eligibility(@RequestParam Long bookingId) {
        return studyHallClient.call(HttpMethod.GET, BASE + "/eligibility", Map.of("bookingId", bookingId), null);
    }

    @GetMapping("/{id:\\d+}")
    @Operation(summary = "One refund with its booking, payment and complete history")
    public JsonNode get(@PathVariable Long id) {
        return studyHallClient.call(HttpMethod.GET, BASE + "/{id}", null, null, id);
    }

    @PostMapping("/{id:\\d+}/approve")
    @Operation(summary = "Approve a request for all or part of the amount; the gateway refund follows")
    public JsonNode approve(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                            @Valid @RequestBody ApproveRequest request) {
        Map<String, Object> body = body(admin);
        body.put("amount", request.amount());
        body.put("note", request.note());
        JsonNode result = studyHallClient.call(HttpMethod.POST, BASE + "/{id}/approve", null, body, id);
        audit(admin, AuditAction.REFUND_APPROVED, result, "Approved refund", null);
        return result;
    }

    @PostMapping("/{id:\\d+}/reject")
    @Operation(summary = "Reject a request; the student sees the reason")
    public JsonNode reject(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                           @Valid @RequestBody RejectRequest request) {
        Map<String, Object> body = body(admin);
        body.put("reason", request.reason());
        JsonNode result = studyHallClient.call(HttpMethod.POST, BASE + "/{id}/reject", null, body, id);
        audit(admin, AuditAction.REFUND_REJECTED, result, "Rejected refund", request.reason());
        return result;
    }

    @PostMapping("/{id:\\d+}/retry")
    @Operation(summary = "Retry a FAILED refund. The gateway is asked first, so money is never sent twice")
    public JsonNode retry(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id) {
        JsonNode result = studyHallClient.call(HttpMethod.POST, BASE + "/{id}/retry", null, body(admin), id);
        audit(admin, AuditAction.REFUND_RETRIED, result, "Retried refund", null);
        return result;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start a refund for a cancelled booking the student did not ask about")
    public JsonNode initiate(@AuthenticationPrincipal AuthenticatedUser admin, @Valid @RequestBody InitiateRequest request) {
        Map<String, Object> body = body(admin);
        body.put("bookingId", request.bookingId());
        body.put("amount", request.amount());
        body.put("reason", request.reason());
        body.put("outsideRules", request.outsideRules());
        JsonNode result = studyHallClient.call(HttpMethod.POST, BASE, null, body);
        audit(admin, AuditAction.REFUND_INITIATED, result, request.outsideRules()
                ? "Started refund (exception to the refund rules allowed)" : "Started refund", request.reason());
        return result;
    }

    @GetMapping("/policy")
    @Operation(summary = "The cancellation and refund rules in force")
    public JsonNode policy() {
        return studyHallClient.call(HttpMethod.GET, BASE + "/policy", null, null);
    }

    @PutMapping("/policy")
    @Operation(summary = "Change the rules. A booking cancelled before keeps the rules of that moment")
    public JsonNode changePolicy(@AuthenticationPrincipal AuthenticatedUser admin, @Valid @RequestBody PolicyRequest r) {
        Map<String, Object> body = body(admin);
        body.put("studentCancellationEnabled", r.studentCancellationEnabled());
        body.put("cancelMinNoticeHours", r.cancelMinNoticeHours());
        body.put("refundRequestsEnabled", r.refundRequestsEnabled());
        body.put("refundMinNoticeHours", r.refundMinNoticeHours());
        body.put("refundRequestWindowDays", r.refundRequestWindowDays());
        JsonNode result = studyHallClient.call(HttpMethod.PUT, BASE + "/policy", null, body);
        auditService.record(admin, AuditAction.REFUND_POLICY_UPDATED, "REFUND_POLICY", null, "Cancellation and refund rules: "
                + "student cancellation " + (r.studentCancellationEnabled() ? "on" : "off") + ", at least "
                + r.cancelMinNoticeHours() + " h before the start; refund requests " + (r.refundRequestsEnabled() ? "on" : "off")
                + ", cancelled at least " + r.refundMinNoticeHours() + " h before the start, requested "
                + (r.refundRequestWindowDays() == null ? "any time" : "within " + r.refundRequestWindowDays() + " days"));
        return result;
    }

    /** The signed-in admin, never a value from the request. */
    private static Map<String, Object> body(AuthenticatedUser admin) {
        Map<String, Object> body = new HashMap<>();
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

    private void audit(AuthenticatedUser admin, AuditAction action, JsonNode refund, String text, String reason) {
        auditService.record(admin, action, "REFUND", refund.path("id").asLong(), text + " "
                + refund.path("refundReference").asText() + " of Rs." + refund.path("amount").asText("?")
                + " for booking " + refund.path("bookingReference").asText("?") + (reason != null ? ": " + reason : ""));
    }
}
