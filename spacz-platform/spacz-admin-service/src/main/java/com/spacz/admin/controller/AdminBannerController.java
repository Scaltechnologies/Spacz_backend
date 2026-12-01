package com.spacz.admin.controller;

import com.spacz.admin.config.OpenApiConfig;
import com.spacz.admin.dto.ActiveRequest;
import com.spacz.admin.dto.BannerDtos.BannerRequest;
import com.spacz.admin.dto.BannerDtos.BannerResponse;
import com.spacz.admin.dto.ReasonRequest;
import com.spacz.admin.entity.Banner;
import com.spacz.admin.security.AuthenticatedUser;
import com.spacz.admin.service.BannerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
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

import java.util.List;

@RestController
@RequestMapping("/api/admin/banners")
@RequiredArgsConstructor
@Validated
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Tag(name = "Admin - Banners", description = "Banners in the student app, including vendor submissions awaiting approval")
public class AdminBannerController {

    private final BannerService bannerService;

    @GetMapping
    @Operation(summary = "All banners (optionally by status), in display order")
    public List<BannerResponse> list(@RequestParam(required = false) Banner.Status status) {
        return bannerService.list(status);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BannerResponse create(@AuthenticationPrincipal AuthenticatedUser admin, @Valid @RequestBody BannerRequest request) {
        return bannerService.create(admin, request);
    }

    @PutMapping("/{id}")
    public BannerResponse update(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                                 @Valid @RequestBody BannerRequest request) {
        return bannerService.update(admin, id, request);
    }

    @PatchMapping("/{id}/active")
    public BannerResponse setActive(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                                    @Valid @RequestBody ActiveRequest request) {
        return bannerService.setActive(admin, id, request.active());
    }

    @PostMapping("/{id}/approve")
    public BannerResponse approve(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id) {
        return bannerService.approve(admin, id);
    }

    @PostMapping("/{id}/reject")
    public BannerResponse reject(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                                 @Valid @RequestBody ReasonRequest request) {
        return bannerService.reject(admin, id, request.reason());
    }

    @PutMapping("/order")
    @Operation(summary = "Set the display order (banner IDs, first shown first)")
    public List<BannerResponse> reorder(@AuthenticationPrincipal AuthenticatedUser admin,
                                        @RequestBody @Size(max = 500) List<@NotNull Long> ids) {
        return bannerService.reorder(admin, ids);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id) {
        bannerService.delete(admin, id);
    }
}
