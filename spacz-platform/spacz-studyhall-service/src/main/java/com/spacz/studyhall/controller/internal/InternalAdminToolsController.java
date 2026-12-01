package com.spacz.studyhall.controller.internal;

import com.spacz.studyhall.dto.hall.CreateStudyHallRequest;
import com.spacz.studyhall.dto.hall.OperatingHoursRequest;
import com.spacz.studyhall.dto.hall.StudyHallDetailResponse;
import com.spacz.studyhall.dto.hall.UpdateStudyHallRequest;
import com.spacz.studyhall.dto.seat.BlockLayoutResponse;
import com.spacz.studyhall.dto.seat.BlockResponse;
import com.spacz.studyhall.dto.seat.CreateBlockRequest;
import com.spacz.studyhall.dto.seat.FloorRequest;
import com.spacz.studyhall.dto.seat.FloorResponse;
import com.spacz.studyhall.dto.seat.UpdateLayoutRequest;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.entity.VendorProfile;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.insights.InsightsService;
import com.spacz.studyhall.kyc.KycService;
import com.spacz.studyhall.repository.StudyHallRepository;
import com.spacz.studyhall.repository.VendorProfileRepository;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.security.Role;
import com.spacz.studyhall.service.SeatingService;
import com.spacz.studyhall.service.StudyHallManagementService;
import com.spacz.studyhall.service.impl.HallImageService;
import com.spacz.studyhall.service.support.CommissionPolicy;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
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
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * Admin tools called by admin-service (internal API key): commission settings, vendor KYC review, revenue /
 * analytics / report data, and creating a study hall for a vendor. Hall changes run through the same services
 * as the Partner app, acting as that vendor, so every validation and ownership rule still applies and the hall
 * still goes through approval.
 */
@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
@Tag(name = "Internal - Admin tools")
public class InternalAdminToolsController {

    private final CommissionPolicy commissionPolicy;
    private final VendorProfileRepository vendorRepository;
    private final StudyHallRepository studyHallRepository;
    private final KycService kycService;
    private final InsightsService insightsService;
    private final StudyHallManagementService managementService;
    private final SeatingService seatingService;
    private final HallImageService hallImageService;

    // ── Commission ──────────────────────────────────────────────────────────────────────────────

    /** {@code commissionPercent} null clears the setting (falls back to the next level). */
    public record CommissionRequest(@DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal commissionPercent) {
    }

    /** {@code configured} null = not set here; {@code effective} is what bookings use. */
    public record CommissionView(BigDecimal configured, BigDecimal effective, BigDecimal vendorConfigured,
                                 BigDecimal platformDefault) {
    }

    @GetMapping("/vendors/{vendorId}/commission")
    @Transactional(readOnly = true)
    public CommissionView vendorCommission(@PathVariable Long vendorId) {
        VendorProfile vendor = vendor(vendorId);
        return new CommissionView(vendor.getCommissionPercent(), commissionPolicy.effectivePercent(vendor),
                vendor.getCommissionPercent(), commissionPolicy.platformDefault());
    }

    @PutMapping("/vendors/{vendorId}/commission")
    @Transactional
    public CommissionView setVendorCommission(@PathVariable Long vendorId, @Valid @RequestBody CommissionRequest request) {
        vendor(vendorId).setCommissionPercent(request.commissionPercent());
        return vendorCommission(vendorId);
    }

    @GetMapping("/studyhalls/{id}/commission")
    @Transactional(readOnly = true)
    public CommissionView hallCommission(@PathVariable Long id) {
        StudyHall hall = hall(id);
        return new CommissionView(hall.getCommissionPercent(), commissionPolicy.effectivePercent(hall),
                hall.getVendor().getCommissionPercent(), commissionPolicy.platformDefault());
    }

    @PutMapping("/studyhalls/{id}/commission")
    @Transactional
    public CommissionView setHallCommission(@PathVariable Long id, @Valid @RequestBody CommissionRequest request) {
        hall(id).setCommissionPercent(request.commissionPercent());
        return hallCommission(id);
    }

    // ── KYC review ──────────────────────────────────────────────────────────────────────────────

    public record KycRejectRequest(@NotBlank @Size(max = 500) String reason) {
    }

    @GetMapping("/vendors/{vendorId}/kyc")
    public KycService.KycView kyc(@PathVariable Long vendorId) {
        return kycService.get(vendorId);
    }

    @GetMapping("/vendors/{vendorId}/kyc/documents/{documentId}/file")
    public ResponseEntity<InputStreamResource> kycFile(@PathVariable Long vendorId, @PathVariable Long documentId) {
        KycService.StoredFile file = kycService.open(vendorId, documentId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .contentLength(file.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(file.filename()).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new InputStreamResource(file.content()));
    }

    @PostMapping("/vendors/{vendorId}/kyc/verify")
    public KycService.KycView verifyKyc(@PathVariable Long vendorId) {
        return kycService.verify(vendorId);
    }

    @PostMapping("/vendors/{vendorId}/kyc/reject")
    public KycService.KycView rejectKyc(@PathVariable Long vendorId, @Valid @RequestBody KycRejectRequest request) {
        return kycService.reject(vendorId, request.reason());
    }

    // ── Insights ────────────────────────────────────────────────────────────────────────────────

    @GetMapping("/insights/revenue")
    @Operation(summary = "Revenue per business day (net = payments - refunds) and SPACZ earnings")
    public InsightsService.RevenueReport revenue(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return insightsService.revenue(from, to);
    }

    @GetMapping("/insights/bookings")
    public InsightsService.BookingReport bookings(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return insightsService.bookings(from, to);
    }

    @GetMapping("/insights/halls")
    public InsightsService.HallReport halls(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return insightsService.halls(from, to);
    }

    // ── Create / set up a study hall for a vendor ───────────────────────────────────────────────

    @PostMapping("/vendors/{vendorId}/studyhalls")
    @ResponseStatus(HttpStatus.CREATED)
    public StudyHallDetailResponse createHall(@PathVariable Long vendorId, @Valid @RequestBody CreateStudyHallRequest request) {
        return managementService.create(actingAs(vendorId), request);
    }

    @PutMapping("/vendors/{vendorId}/studyhalls/{id}")
    public StudyHallDetailResponse updateHall(@PathVariable Long vendorId, @PathVariable Long id,
                                              @Valid @RequestBody UpdateStudyHallRequest request) {
        return managementService.update(actingAs(vendorId), id, request);
    }

    @PutMapping("/vendors/{vendorId}/studyhalls/{id}/operating-hours")
    public StudyHallDetailResponse operatingHours(@PathVariable Long vendorId, @PathVariable Long id,
                                                  @Valid @RequestBody OperatingHoursRequest request) {
        return managementService.replaceOperatingHours(vendorId, id, request);
    }

    @PostMapping(value = "/vendors/{vendorId}/studyhalls/{id}/images/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public StudyHallDetailResponse uploadImage(@PathVariable Long vendorId, @PathVariable Long id,
                                               @RequestPart("file") MultipartFile file,
                                               @RequestParam(required = false) String caption,
                                               @RequestParam(defaultValue = "false") boolean cover) {
        return hallImageService.upload(vendorId, id, file, caption, cover);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/amenities")
    public StudyHallDetailResponse amenities(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody Set<Long> amenityIds) {
        return managementService.addAmenities(vendorId, id, amenityIds);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/programs")
    public StudyHallDetailResponse programs(@PathVariable Long vendorId, @PathVariable Long id, @RequestBody Set<Long> programIds) {
        return managementService.addPrograms(vendorId, id, programIds);
    }

    @GetMapping("/vendors/{vendorId}/studyhalls/{id}/floors")
    public List<FloorResponse> floors(@PathVariable Long vendorId, @PathVariable Long id) {
        return seatingService.listFloors(vendorId, id);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/floors")
    @ResponseStatus(HttpStatus.CREATED)
    public FloorResponse createFloor(@PathVariable Long vendorId, @PathVariable Long id, @Valid @RequestBody FloorRequest request) {
        return seatingService.createFloor(vendorId, id, request);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/blocks")
    @ResponseStatus(HttpStatus.CREATED)
    public BlockResponse createBlock(@PathVariable Long vendorId, @PathVariable Long id, @Valid @RequestBody CreateBlockRequest request) {
        return seatingService.createBlock(vendorId, id, request);
    }

    @PutMapping("/vendors/{vendorId}/studyhalls/{id}/blocks/{blockId}/layout")
    public BlockLayoutResponse layout(@PathVariable Long vendorId, @PathVariable Long id, @PathVariable Long blockId,
                                      @Valid @RequestBody UpdateLayoutRequest request) {
        return seatingService.updateLayout(vendorId, id, blockId, request);
    }

    @PostMapping("/vendors/{vendorId}/studyhalls/{id}/submit")
    public StudyHallDetailResponse submit(@PathVariable Long vendorId, @PathVariable Long id) {
        return managementService.submitForApproval(actingAs(vendorId), id);
    }

    /** The vendor that owns the hall: every ownership and status rule of the Partner app applies. */
    private AuthenticatedUser actingAs(Long vendorId) {
        VendorProfile vendor = vendor(vendorId);
        return new AuthenticatedUser(vendor.getVendorId(), vendor.getEmail(), Role.VENDOR);
    }

    private VendorProfile vendor(Long vendorId) {
        return vendorRepository.findByVendorId(vendorId).orElseThrow(() -> new ResourceNotFoundException("Vendor", vendorId));
    }

    private StudyHall hall(Long id) {
        return studyHallRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Study hall", id));
    }
}
