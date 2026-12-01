package com.spacz.studyhall.controller;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.entity.KycDocumentType;
import com.spacz.studyhall.kyc.KycService;
import com.spacz.studyhall.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/vendors/me/kyc")
@RequiredArgsConstructor
@PreAuthorize("hasRole('VENDOR')")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Tag(name = "Vendor KYC", description = "Upload KYC documents and submit them for admin verification")
public class VendorKycController {

    private final KycService kycService;

    @GetMapping
    @Operation(summary = "My KYC status and uploaded documents")
    public KycService.KycView get(@AuthenticationPrincipal AuthenticatedUser vendor) {
        return kycService.get(vendor.userId());
    }

    @PutMapping(path = "/documents/{type}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload (or replace) a KYC document: JPEG, PNG or PDF, at most about 1.8 MB")
    public KycService.KycView upload(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable KycDocumentType type,
                                     @RequestPart("file") MultipartFile file,
                                     @RequestParam(required = false) String documentNumber) {
        return kycService.upload(vendor.userId(), type, documentNumber, file);
    }

    @PostMapping("/submit")
    @Operation(summary = "Submit the uploaded documents for verification (PAN card or Aadhaar required)")
    public KycService.KycView submit(@AuthenticationPrincipal AuthenticatedUser vendor) {
        return kycService.submit(vendor.userId());
    }
}
