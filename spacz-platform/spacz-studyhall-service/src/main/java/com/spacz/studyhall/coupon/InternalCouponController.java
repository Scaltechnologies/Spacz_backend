package com.spacz.studyhall.coupon;

import com.spacz.studyhall.coupon.CouponViews.ActiveRequest;
import com.spacz.studyhall.coupon.CouponViews.AdminCoupon;
import com.spacz.studyhall.coupon.CouponViews.CouponRequest;
import com.spacz.studyhall.coupon.CouponViews.RedemptionView;
import com.spacz.studyhall.coupon.CouponViews.State;
import com.spacz.studyhall.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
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

/** Called by admin-service only (internal API key; the gateway denies /internal/** from outside). */
@RestController
@RequestMapping("/internal/coupons")
@RequiredArgsConstructor
@Tag(name = "Internal - Coupons", description = "Coupon management for admin-service")
@SecurityRequirement(name = "internalApiKey")
public class InternalCouponController {

    private final CouponAdminService service;

    @GetMapping
    @Operation(summary = "Search coupons with their usage (state omitted = all except archived)")
    public PageResponse<AdminCoupon> search(@RequestParam(required = false) String q,
                                            @RequestParam(required = false) State state,
                                            @RequestParam(required = false) Long studyHallId,
                                            @PageableDefault(size = 20) Pageable pageable) {
        return service.search(q, state, studyHallId, pageable);
    }

    @GetMapping("/{id:\\d+}")
    public AdminCoupon get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AdminCoupon create(@Valid @RequestBody CouponRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id:\\d+}")
    public AdminCoupon update(@PathVariable Long id, @Valid @RequestBody CouponRequest request) {
        return service.update(id, request);
    }

    @PatchMapping("/{id:\\d+}/active")
    public AdminCoupon setActive(@PathVariable Long id, @Valid @RequestBody ActiveRequest request) {
        return service.setActive(id, request.active(), request.adminId());
    }

    @DeleteMapping("/{id:\\d+}")
    @Operation(summary = "Archive: unusable and hidden, but its redemption history stays")
    public AdminCoupon archive(@PathVariable Long id, @RequestParam(required = false) Long adminId) {
        return service.archive(id, adminId);
    }

    @GetMapping("/redemptions")
    @Operation(summary = "Who used which coupon on which booking, newest first")
    public PageResponse<RedemptionView> redemptions(@RequestParam(required = false) Long couponId,
                                                    @RequestParam(required = false) Long userId,
                                                    @RequestParam(required = false) RedemptionStatus status,
                                                    @PageableDefault(size = 20) Pageable pageable) {
        return service.adminRedemptions(couponId, userId, status, pageable);
    }
}
