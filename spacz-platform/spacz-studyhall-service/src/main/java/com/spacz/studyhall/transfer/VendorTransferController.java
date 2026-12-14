package com.spacz.studyhall.transfer;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.controller.ApiErrorResponses;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.transfer.TransferViews.BookingTransferHistory;
import com.spacz.studyhall.transfer.TransferViews.RejectRequest;
import com.spacz.studyhall.transfer.TransferViews.VendorTransferView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The hall's side of membership transfers: the owner, or an incharge whose halls / floors cover the seat. Requests
 * at other vendors' halls (or outside an incharge's reach) answer 404.
 */
@RestController
@RequestMapping("/api/vendors/me")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
@Tag(name = "Membership transfers (halls)", description = "Accept or reject students' booking transfer requests")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@ApiErrorResponses
public class VendorTransferController {

    private final BookingTransferService transferService;

    @GetMapping("/transfers")
    @Operation(summary = "Transfer requests at my halls, newest first",
            description = "Filter by status (PENDING, APPROVED, REJECTED, CANCELLED) and/or hall.")
    public PageResponse<VendorTransferView> list(@AuthenticationPrincipal AuthenticatedUser caller,
                                                 @RequestParam(required = false) TransferStatus status,
                                                 @RequestParam(required = false) Long studyHallId,
                                                 @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        return transferService.vendorRequests(caller, status, studyHallId, pageable);
    }

    @GetMapping("/transfers/{transferId}")
    @Operation(summary = "One transfer request")
    public VendorTransferView get(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long transferId) {
        return transferService.vendorRequest(caller, transferId);
    }

    @PostMapping("/transfers/{transferId}/approve")
    @Operation(summary = "Accept: the booking moves to the recipient",
            description = "Re-checks the request, booking and recipient under a lock; on success the booking (same ID, "
                    + "seat, dates and payments) belongs to the recipient. 409 TRANSFER_ALREADY_PROCESSED / "
                    + "TRANSFER_NOT_ELIGIBLE / TRANSFER_OWNER_CHANGED / RECIPIENT_NOT_ELIGIBLE.")
    public VendorTransferView approve(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long transferId) {
        return transferService.approve(caller, transferId);
    }

    @PostMapping("/transfers/{transferId}/reject")
    @Operation(summary = "Reject: the booking stays with its holder",
            description = "The optional reason is shown to the student. 409 TRANSFER_ALREADY_PROCESSED.")
    public VendorTransferView reject(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long transferId,
                                     @Valid @RequestBody(required = false) RejectRequest request) {
        return transferService.reject(caller, transferId, request == null ? null : request.reason());
    }

    @GetMapping("/bookings/{bookingId}/transfers")
    @Operation(summary = "A booking's ownership chain and every transfer request on it",
            description = "The first link's `from` is the original customer; the last link's `to` is the current holder.")
    public BookingTransferHistory bookingTransfers(@AuthenticationPrincipal AuthenticatedUser caller,
                                                   @PathVariable Long bookingId) {
        return transferService.bookingHistory(caller, bookingId);
    }
}
