package com.spacz.admin.controller;

import com.spacz.admin.config.OpenApiConfig;
import com.spacz.admin.dto.BannerDtos.BannerRequest;
import com.spacz.admin.dto.BannerDtos.BannerResponse;
import com.spacz.admin.dto.BannerDtos.PublicBanner;
import com.spacz.admin.dto.MediaUploadResponse;
import com.spacz.admin.security.AuthenticatedUser;
import com.spacz.admin.service.BannerService;
import com.spacz.admin.service.MediaImageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** Live banners for the student app (public), and banner submissions by vendors (approved by an admin). */
@RestController
@RequiredArgsConstructor
@Tag(name = "Banners")
public class BannerController {

    private final BannerService bannerService;
    private final MediaImageService mediaImageService;

    @GetMapping("/api/banners")
    @Operation(summary = "Live banners (public): for everyone, plus those for studyHallId when given")
    public List<PublicBanner> live(@RequestParam(required = false) Long studyHallId) {
        return bannerService.live(studyHallId);
    }

    @GetMapping("/api/banners/mine")
    @PreAuthorize("hasRole('VENDOR')")
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    public List<BannerResponse> mine(@AuthenticationPrincipal AuthenticatedUser vendor) {
        return bannerService.mine(vendor.userId());
    }

    @PostMapping("/api/banners/mine")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('VENDOR')")
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    @Operation(summary = "Submit a banner for my study halls (shown after admin approval)")
    public BannerResponse submit(@AuthenticationPrincipal AuthenticatedUser vendor, @Valid @RequestBody BannerRequest request) {
        return bannerService.submit(vendor.userId(), request);
    }

    @PutMapping("/api/banners/mine/{id}")
    @PreAuthorize("hasRole('VENDOR')")
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    @Operation(summary = "Change my banner (it goes back for approval)")
    public BannerResponse update(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long id,
                                 @Valid @RequestBody BannerRequest request) {
        return bannerService.updateMine(vendor.userId(), id, request);
    }

    @DeleteMapping("/api/banners/mine/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('VENDOR')")
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    public void delete(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long id) {
        bannerService.deleteMine(vendor.userId(), id);
    }

    @PostMapping(value = "/api/banners/media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('VENDOR')")
    @SecurityRequirement(name = OpenApiConfig.BEARER)
    @Operation(summary = "Upload a banner image (JPEG or PNG, at most about 1.8 MB)")
    public MediaUploadResponse uploadImage(@RequestPart("file") MultipartFile file) {
        return mediaImageService.upload(file);
    }
}
