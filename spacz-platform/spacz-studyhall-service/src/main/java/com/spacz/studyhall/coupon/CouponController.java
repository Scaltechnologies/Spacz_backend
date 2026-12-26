package com.spacz.studyhall.coupon;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.controller.ApiErrorResponses;
import com.spacz.studyhall.coupon.CouponViews.RedemptionView;
import com.spacz.studyhall.coupon.CouponViews.StudentCoupon;
import com.spacz.studyhall.coupon.CouponViews.VendorCoupon;
import com.spacz.studyhall.dto.PageResponse;
import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/** Coupons for students (what can I use?) and partners (read only). Applying one: see BookingController. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Coupons", description = "Discount codes entered at checkout")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@ApiErrorResponses
public class CouponController {

    private final CouponAdminService service;

    @GetMapping("/api/coupons/available")
    @PreAuthorize("hasRole('USER')")
    @Operation(summary = "Coupons I can see, usable ones first",
            description = "Give studyHallId, plan and amount (the seat price before any discount) to check eligibility and "
                    + "get an estimated discount for a checkout. The exact price comes from the booking quote.")
    public List<StudentCoupon> available(@AuthenticationPrincipal AuthenticatedUser user,
                                         @RequestParam(required = false) Long studyHallId,
                                         @RequestParam(required = false) BookingPlan plan,
                                         @RequestParam(required = false) BigDecimal amount) {
        return service.available(user.userId(), studyHallId, plan, amount);
    }

    @GetMapping("/api/vendors/me/coupons")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Coupons valid at my study halls, with their use there (read only)")
    public List<VendorCoupon> vendorCoupons(@AuthenticationPrincipal AuthenticatedUser vendor,
                                            @RequestParam(required = false) Long studyHallId) {
        return service.vendorCoupons(vendor.userId(), studyHallId);
    }

    @GetMapping("/api/vendors/me/coupons/{id:\\d+}")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "One coupon valid at my study halls")
    public VendorCoupon vendorCoupon(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long id) {
        return service.vendorCoupon(vendor.userId(), id);
    }

    @GetMapping("/api/vendors/me/coupons/redemptions")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Bookings at my study halls that used a coupon, with the actual discount, newest first")
    public PageResponse<RedemptionView> vendorRedemptions(@AuthenticationPrincipal AuthenticatedUser vendor,
                                                          @RequestParam(required = false) Long couponId,
                                                          @RequestParam(required = false) Long studyHallId,
                                                          @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        return service.vendorRedemptions(vendor.userId(), couponId, studyHallId, pageable);
    }
}
