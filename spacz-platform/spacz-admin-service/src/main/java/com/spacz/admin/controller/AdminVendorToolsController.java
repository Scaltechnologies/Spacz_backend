package com.spacz.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.admin.client.StudyHallServiceClient;
import com.spacz.admin.config.OpenApiConfig;
import com.spacz.admin.dto.ReasonRequest;
import com.spacz.admin.entity.AuditAction;
import com.spacz.admin.security.AuthenticatedUser;
import com.spacz.admin.service.AuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * Commission settings, vendor KYC review, and creating a study hall for a vendor. Hall set-up is passed to
 * studyhall-service, which applies the same validation, ownership and approval rules as the Partner app.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Tag(name = "Admin - Vendor tools", description = "Commission, KYC and admin-created study halls")
public class AdminVendorToolsController {

    private final StudyHallServiceClient studyHallClient;
    private final AuditService auditService;

    /** null clears the setting (the hall falls back to its vendor, the vendor to the platform default). */
    public record CommissionRequest(@DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal commissionPercent) {
    }

    // ── Commission ──────────────────────────────────────────────────────────────────────────────

    @GetMapping("/vendors/{vendorId}/commission")
    public JsonNode vendorCommission(@PathVariable Long vendorId) {
        return studyHallClient.call(HttpMethod.GET, "/internal/vendors/{id}/commission", null, null, vendorId);
    }

    @PutMapping("/vendors/{vendorId}/commission")
    @Operation(summary = "Set a vendor's commission percentage (null = platform default)")
    public JsonNode setVendorCommission(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long vendorId,
                                        @Valid @RequestBody CommissionRequest request) {
        JsonNode result = studyHallClient.call(HttpMethod.PUT, "/internal/vendors/{id}/commission", null, request, vendorId);
        auditService.record(admin, AuditAction.VENDOR_COMMISSION_UPDATED, "VENDOR", vendorId,
                "Commission set to " + describe(request.commissionPercent()));
        return result;
    }

    @GetMapping("/studyhalls/{id}/commission")
    public JsonNode hallCommission(@PathVariable Long id) {
        return studyHallClient.call(HttpMethod.GET, "/internal/studyhalls/{id}/commission", null, null, id);
    }

    @PutMapping("/studyhalls/{id}/commission")
    @Operation(summary = "Set a study hall's commission percentage (null = the vendor's)")
    public JsonNode setHallCommission(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                                      @Valid @RequestBody CommissionRequest request) {
        JsonNode result = studyHallClient.call(HttpMethod.PUT, "/internal/studyhalls/{id}/commission", null, request, id);
        auditService.record(admin, AuditAction.STUDY_HALL_COMMISSION_UPDATED, "STUDY_HALL", id,
                "Commission set to " + describe(request.commissionPercent()));
        return result;
    }

    // ── KYC ─────────────────────────────────────────────────────────────────────────────────────

    @GetMapping("/vendors/{vendorId}/kyc")
    @Operation(summary = "A vendor's KYC status and submitted documents")
    public JsonNode kyc(@PathVariable Long vendorId) {
        return studyHallClient.call(HttpMethod.GET, "/internal/vendors/{id}/kyc", null, null, vendorId);
    }

    @GetMapping("/vendors/{vendorId}/kyc/documents/{documentId}/file")
    @Operation(summary = "View a submitted KYC document (admins only, never cached)")
    public ResponseEntity<byte[]> kycFile(@PathVariable Long vendorId, @PathVariable Long documentId) {
        ResponseEntity<byte[]> file = studyHallClient.file("/internal/vendors/{id}/kyc/documents/{doc}/file", vendorId, documentId);
        MediaType type = file.getHeaders().getContentType() != null ? file.getHeaders().getContentType() : MediaType.APPLICATION_OCTET_STREAM;
        return ResponseEntity.ok().contentType(type)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, file.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .body(file.getBody());
    }

    @PostMapping("/vendors/{vendorId}/kyc/verify")
    @Operation(summary = "Verify a vendor's submitted KYC")
    public JsonNode verifyKyc(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long vendorId) {
        JsonNode result = studyHallClient.call(HttpMethod.POST, "/internal/vendors/{id}/kyc/verify", null, null, vendorId);
        auditService.record(admin, AuditAction.VENDOR_KYC_VERIFIED, "VENDOR", vendorId, "KYC verified");
        return result;
    }

    @PostMapping("/vendors/{vendorId}/kyc/reject")
    @Operation(summary = "Reject a vendor's KYC with a reason (shown to the vendor)")
    public JsonNode rejectKyc(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long vendorId,
                              @Valid @RequestBody ReasonRequest request) {
        JsonNode result = studyHallClient.call(HttpMethod.POST, "/internal/vendors/{id}/kyc/reject", null,
                Map.of("reason", request.reason()), vendorId);
        auditService.record(admin, AuditAction.VENDOR_KYC_REJECTED, "VENDOR", vendorId, "KYC rejected: " + request.reason());
        return result;
    }

    // ── Create a study hall for a vendor ────────────────────────────────────────────────────────

    @PostMapping("/vendors/{vendorId}/studyhalls")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a DRAFT study hall owned by the vendor (same fields and rules as the Partner app)")
    public JsonNode createHall(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long vendorId,
                               @RequestBody JsonNode request) {
        JsonNode hall = studyHallClient.call(HttpMethod.POST, "/internal/vendors/{v}/studyhalls", null, request, vendorId);
        auditService.record(admin, AuditAction.STUDY_HALL_CREATED_BY_ADMIN, "STUDY_HALL",
                hall.path("id").isNumber() ? hall.path("id").asLong() : null,
                "Created study hall '" + hall.path("name").asText() + "' for vendor " + vendorId);
        return hall;
    }

    @PutMapping("/vendors/{vendorId}/studyhalls/{id}")
    public JsonNode updateHall(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody JsonNode request) {
        return studyHallClient.call(HttpMethod.PUT, "/internal/vendors/{v}/studyhalls/{id}", null, request, vendorId, id);
    }

    @PutMapping("/vendors/{vendorId}/studyhalls/{id}/operating-hours")
    public JsonNode operatingHours(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody JsonNode request) {
        return studyHallClient.call(HttpMethod.PUT, "/internal/vendors/{v}/studyhalls/{id}/operating-hours", null, request, vendorId, id);
    }

    @PostMapping(value = "/vendors/{vendorId}/studyhalls/{id}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public JsonNode uploadImage(@PathVariable Long vendorId, @PathVariable Long id, @RequestPart("file") MultipartFile file,
                                @RequestParam(defaultValue = "false") boolean cover) {
        Map<String, Object> query = new HashMap<>();
        query.put("cover", cover);
        return studyHallClient.upload("/internal/vendors/{v}/studyhalls/{id}/images/upload", file, query, vendorId, id);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/amenities")
    public JsonNode amenities(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody JsonNode amenityIds) {
        return studyHallClient.call(HttpMethod.POST, "/internal/vendors/{v}/studyhalls/{id}/amenities", null, amenityIds, vendorId, id);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/programs")
    public JsonNode programs(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody JsonNode programIds) {
        return studyHallClient.call(HttpMethod.POST, "/internal/vendors/{v}/studyhalls/{id}/programs", null, programIds, vendorId, id);
    }

    @GetMapping("/vendors/{vendorId}/studyhalls/{id}/floors")
    public JsonNode floors(@PathVariable Long vendorId, @PathVariable Long id) {
        return studyHallClient.call(HttpMethod.GET, "/internal/vendors/{v}/studyhalls/{id}/floors", null, null, vendorId, id);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/floors")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode createFloor(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody JsonNode request) {
        return studyHallClient.call(HttpMethod.POST, "/internal/vendors/{v}/studyhalls/{id}/floors", null, request, vendorId, id);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/blocks")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode createBlock(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody JsonNode request) {
        return studyHallClient.call(HttpMethod.POST, "/internal/vendors/{v}/studyhalls/{id}/blocks", null, request, vendorId, id);
    }

    @PutMapping("/vendors/{vendorId}/studyhalls/{id}/blocks/{blockId}/layout")
    public JsonNode layout(@PathVariable Long vendorId, @PathVariable Long id, @PathVariable Long blockId,
                           @RequestBody JsonNode request) {
        return studyHallClient.call(HttpMethod.PUT, "/internal/vendors/{v}/studyhalls/{id}/blocks/{b}/layout", null,
                request, vendorId, id, blockId);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/submit")
    @Operation(summary = "Submit the hall for approval (it still needs the normal admin approval to go live)")
    public JsonNode submit(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long vendorId, @PathVariable Long id) {
        JsonNode hall = studyHallClient.call(HttpMethod.POST, "/internal/vendors/{v}/studyhalls/{id}/submit", null, null, vendorId, id);
        auditService.record(admin, AuditAction.STUDY_HALL_SUBMITTED_BY_ADMIN, "STUDY_HALL", id,
                "Submitted study hall '" + hall.path("name").asText() + "' for approval");
        return hall;
    }

    private static String describe(BigDecimal percent) {
        return percent == null ? "default" : percent.stripTrailingZeros().toPlainString() + "%";
    }
}
