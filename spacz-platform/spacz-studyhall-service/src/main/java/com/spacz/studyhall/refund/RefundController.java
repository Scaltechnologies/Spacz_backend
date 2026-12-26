package com.spacz.studyhall.refund;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.controller.ApiErrorResponses;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.refund.RefundViews.CreateRefundRequest;
import com.spacz.studyhall.refund.RefundViews.Eligibility;
import com.spacz.studyhall.refund.RefundViews.RefundView;
import com.spacz.studyhall.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Refunds for students (ask and follow) and partners (follow only). Deciding is for admins, via admin-service. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Refunds", description = "Refund requests for cancelled bookings that were paid online")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@ApiErrorResponses
public class RefundController {

    private final RefundService refunds;
    private final RefundQueryService queries;

    @GetMapping("/api/refunds/eligibility")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Can I ask for a refund of this booking?",
            description = "eligible=false comes with a code and a message to show. maxAmount is what was paid for the seat; "
                    + "an admin decides the amount. Includes the booking's refund if there already is one.")
    public Eligibility eligibility(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam Long bookingId) {
        return queries.eligibility(user.userId(), bookingId);
    }

    @PostMapping("/api/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Ask for a refund of my cancelled booking",
            description = "No money moves yet: an admin reviews the request. 422 REFUND_NOT_ELIGIBLE, "
                    + "409 REFUND_IN_PROGRESS / ALREADY_REFUNDED.")
    public RefundView request(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody CreateRefundRequest request) {
        return queries.mine(user.userId(), refunds.request(user.userId(), request.bookingId(), request.reason()).getId());
    }

    @GetMapping("/api/refunds/me")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "My refunds, newest first")
    public PageResponse<RefundView> mine(@AuthenticationPrincipal AuthenticatedUser user,
                                         @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        return queries.mine(user.userId(), pageable);
    }

    @GetMapping("/api/refunds/{id:\\d+}")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "One of my refunds with its steps")
    public RefundView mine(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long id) {
        return queries.mine(user.userId(), id);
    }

    @GetMapping("/api/vendors/me/refunds")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Refunds of bookings at my study halls, newest first (read only)")
    public PageResponse<RefundView> forVendor(@AuthenticationPrincipal AuthenticatedUser vendor,
                                              @RequestParam(required = false) Long studyHallId,
                                              @RequestParam(required = false) RefundStatus status,
                                              @RequestParam(required = false) Long bookingId,
                                              @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        return queries.forVendor(vendor.userId(), studyHallId, status, bookingId, pageable);
    }

    @GetMapping("/api/vendors/me/refunds/{id:\\d+}")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "One refund at my study halls with its steps (read only)")
    public RefundView forVendor(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long id) {
        return queries.forVendor(vendor.userId(), id);
    }
}
