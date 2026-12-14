package com.spacz.studyhall.transfer;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.controller.ApiErrorResponses;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.transfer.TransferViews.BookingTransferInfo;
import com.spacz.studyhall.transfer.TransferViews.RecipientCheck;
import com.spacz.studyhall.transfer.TransferViews.RecipientRequest;
import com.spacz.studyhall.transfer.TransferViews.TransferView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * A student transferring one of their bookings (seat membership) to another registered student. The caller is
 * always the authenticated student; the booking changes hands only when the hall accepts.
 */
@RestController
@RequestMapping("/api/bookings")
@RequiredArgsConstructor
@PreAuthorize("hasRole('USER')")
@Tag(name = "Membership transfers (students)", description = "Hand a confirmed booking to another SPACZ user")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@ApiErrorResponses
public class BookingTransferController {

    private final BookingTransferService transferService;

    @GetMapping("/{id}/transfer")
    @Operation(summary = "Transfer state of one of my bookings",
            description = "Whether it can be transferred now (and why not), my latest request on it, and who transferred "
                    + "it to me if it came that way. Also answers, with owner=false, for a booking I transferred away.")
    public BookingTransferInfo info(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long id) {
        return transferService.bookingInfo(user.userId(), id);
    }

    @PostMapping("/{id}/transfer/validate-recipient")
    @Operation(summary = "Check a recipient's SPACZ ID before transferring",
            description = "Returns the recipient's short display name (first name and last initial) only. "
                    + "422 INVALID_SPACZ_ID / CANNOT_TRANSFER_TO_SELF / TRANSFER_NOT_ELIGIBLE, 404 RECIPIENT_NOT_FOUND, "
                    + "409 RECIPIENT_HAS_BOOKING / TRANSFER_ALREADY_PENDING.")
    public RecipientCheck validate(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long id,
                                   @Valid @RequestBody RecipientRequest request) {
        return transferService.validateRecipient(user.userId(), id, request.spaczId());
    }

    @PostMapping("/{id}/transfer")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Ask the hall to transfer this booking to another SPACZ user",
            description = "Creates a PENDING request (same checks as validate-recipient). The booking stays mine until "
                    + "the hall accepts; nothing is charged or refunded.")
    public TransferView request(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long id,
                                @Valid @RequestBody RecipientRequest request) {
        return transferService.request(user.userId(), id, request.spaczId());
    }

    @GetMapping("/transfers/me")
    @Operation(summary = "Transfer requests I made, newest first")
    public PageResponse<TransferView> mine(@AuthenticationPrincipal AuthenticatedUser user,
                                           @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        return transferService.myRequests(user.userId(), pageable);
    }

    @PostMapping("/transfers/{transferId}/cancel")
    @Operation(summary = "Withdraw my PENDING transfer request",
            description = "409 TRANSFER_ALREADY_PROCESSED once the hall has accepted or rejected it.")
    public TransferView cancel(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long transferId) {
        return transferService.cancel(user.userId(), transferId);
    }
}
