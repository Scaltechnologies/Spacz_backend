package com.spacz.studyhall.coupon;

import com.spacz.studyhall.notify.NotificationEvent;
import com.spacz.studyhall.notify.Notifications;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Coupon notifications (in-app only: they accompany the booking-confirmed push). Never fails the booking. */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponNotifier {

    private final Notifications notifications;

    void redeemed(CouponRedemption r) {
        try {
            notifications.send(NotificationEvent.toUser(r.getUserId(), "USER", "BOOKING", "COUPON_APPLIED",
                            "Coupon " + r.getCouponCode() + " applied",
                            "You saved Rs." + r.getDiscountAmount() + " on your booking.")
                    .about("BOOKING", r.getBookingId()).with("screen", "booking").with("bookingId", r.getBookingId()).inAppOnly());
            notifications.send(NotificationEvent.toUser(r.getVendorId(), "VENDOR", "BOOKING", "COUPON_REDEEMED",
                            "Coupon " + r.getCouponCode() + " used",
                            "A student used it on a booking at your hall. Discount: Rs." + r.getDiscountAmount() + ".")
                    .about("BOOKING", r.getBookingId()).with("screen", "vendor-coupons").with("bookingId", r.getBookingId()).inAppOnly());
        } catch (RuntimeException ex) {
            log.warn("Could not queue coupon notification: {}", ex.getMessage());
        }
    }
}
