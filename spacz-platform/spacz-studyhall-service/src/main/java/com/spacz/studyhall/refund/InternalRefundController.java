package com.spacz.studyhall.refund;

import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.refund.RefundViews.AdminRefund;
import com.spacz.studyhall.refund.RefundViews.ApproveRequest;
import com.spacz.studyhall.refund.RefundViews.Eligibility;
import com.spacz.studyhall.refund.RefundViews.InitiateRequest;
import com.spacz.studyhall.refund.RefundViews.Policy;
import com.spacz.studyhall.refund.RefundViews.PolicyRequest;
import com.spacz.studyhall.refund.RefundViews.RejectRequest;
import com.spacz.studyhall.refund.RefundViews.RetryRequest;
import com.spacz.studyhall.refund.RefundViews.Summary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** Called by admin-service only (internal API key; the gateway denies /internal/** from outside). */
@RestController
@RequestMapping("/internal/refunds")
@RequiredArgsConstructor
@Tag(name = "Internal - Refunds", description = "Refund decisions and history for admin-service")
@SecurityRequirement(name = "internalApiKey")
public class InternalRefundController {

    private final RefundService refunds;
    private final RefundQueryService queries;
    private final CancellationPolicyService policy;

    @GetMapping
    @Operation(summary = "Search refunds; q matches refund, booking and gateway references")
    public PageResponse<AdminRefund> search(@RequestParam(required = false) String q,
                                            @RequestParam(required = false) RefundStatus status,
                                            @RequestParam(required = false) RefundSource source,
                                            @RequestParam(required = false) Long studyHallId,
                                            @RequestParam(required = false) Long vendorId,
                                            @RequestParam(required = false) Long userId,
                                            @RequestParam(required = false) Long bookingId,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                            @PageableDefault(size = 20) Pageable pageable) {
        return queries.search(new RefundQueryService.Filter(q, status, source, studyHallId, vendorId, userId, bookingId,
                from, to), pageable);
    }

    @GetMapping("/summary")
    @Operation(summary = "Count and amount per status, and whether refunds are switched on")
    public Summary summary() {
        return queries.summary();
    }

    @GetMapping("/eligibility")
    public Eligibility eligibility(@RequestParam Long bookingId) {
        return queries.adminEligibility(bookingId);
    }

    @GetMapping("/policy")
    @Operation(summary = "The cancellation and refund rules in force")
    public Policy policy() {
        return Policy.of(policy.current());
    }

    @PutMapping("/policy")
    @Operation(summary = "Change the rules, for cancellations from now on")
    public Policy changePolicy(@Valid @RequestBody PolicyRequest r) {
        return Policy.of(policy.change(r.studentCancellationEnabled(), r.cancelMinNoticeHours(), r.refundRequestsEnabled(),
                r.refundMinNoticeHours(), r.refundRequestWindowDays(), r.adminId()));
    }

    @GetMapping("/{id:\\d+}")
    @Operation(summary = "One refund with its full audit history")
    public AdminRefund get(@PathVariable Long id) {
        return queries.get(id);
    }

    @PostMapping("/{id:\\d+}/approve")
    public AdminRefund approve(@PathVariable Long id, @Valid @RequestBody ApproveRequest request) {
        refunds.approve(id, request.adminId(), request.amount(), request.note());
        return queries.get(id);
    }

    @PostMapping("/{id:\\d+}/reject")
    public AdminRefund reject(@PathVariable Long id, @Valid @RequestBody RejectRequest request) {
        refunds.reject(id, request.adminId(), request.reason());
        return queries.get(id);
    }

    @PostMapping("/{id:\\d+}/retry")
    public AdminRefund retry(@PathVariable Long id, @Valid @RequestBody RetryRequest request) {
        refunds.retry(id, request.adminId());
        return queries.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start a refund for a cancelled booking without a request (approved at once)")
    public AdminRefund initiate(@Valid @RequestBody InitiateRequest request) {
        return queries.get(refunds.initiate(request.bookingId(), request.adminId(), request.amount(), request.reason(),
                request.outsideRules()).getId());
    }
}
