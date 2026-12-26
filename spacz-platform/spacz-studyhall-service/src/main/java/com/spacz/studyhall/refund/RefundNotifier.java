package com.spacz.studyhall.refund;

import com.spacz.studyhall.notify.NotificationEvent;
import com.spacz.studyhall.notify.Notifications;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Refund notifications. Delivered after commit; a problem here never affects the refund. */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundNotifier {

    private final Notifications notifications;

    void requested(Refund r) {
        student(r, "REFUND_REQUESTED", "Refund requested", "We received your refund request for booking "
                + r.getBookingReference() + ". Our team will review it and let you know.", false);
        vendor(r, "REFUND_REQUESTED", "Refund requested", "A student asked for a refund of booking "
                + r.getBookingReference() + ". The SPACZ team will review it.");
        send(NotificationEvent.toAdmins("REQUEST", "REFUND_REQUESTED", "New refund request",
                "Booking " + r.getBookingReference() + ", up to Rs." + r.getMaxAmount() + ".")
                .about("REFUND", r.getId()).with("screen", "admin-refunds").with("bookingId", r.getBookingId()));
    }

    void approved(Refund r) {
        student(r, "REFUND_APPROVED", "Refund approved", "Rs." + r.getAmount() + " for booking " + r.getBookingReference()
                + " will be returned to your original payment method.", true);
        vendor(r, "REFUND_APPROVED", "Refund approved", "Rs." + r.getAmount() + " will be refunded for booking "
                + r.getBookingReference() + ". Your share of it is taken back from your earnings.");
    }

    void rejected(Refund r) {
        student(r, "REFUND_REJECTED", "Refund request declined", "Your refund request for booking "
                + r.getBookingReference() + " was declined. Reason: " + r.getRejectionReason(), true);
        vendor(r, "REFUND_REJECTED", "Refund declined", "The refund request for booking " + r.getBookingReference()
                + " was declined.");
    }

    void processing(Refund r) {
        student(r, "REFUND_PROCESSING", "Refund in progress", "Your refund of Rs." + r.getAmount() + " for booking "
                + r.getBookingReference() + " is being processed.", false);
    }

    void completed(Refund r) {
        student(r, "REFUND_COMPLETED", "Refund completed", "Rs." + r.getAmount() + " for booking " + r.getBookingReference()
                + " was refunded to your original payment method. Your bank may take a few days to show it.", true);
        vendor(r, "REFUND_COMPLETED", "Refund completed", "Rs." + r.getAmount() + " was refunded for booking "
                + r.getBookingReference() + ".");
    }

    void failed(Refund r) {
        student(r, "REFUND_FAILED", "Refund delayed", "Your refund of Rs." + r.getAmount() + " for booking "
                + r.getBookingReference() + " could not be completed yet. Our team has been informed and will follow up.", true);
        send(NotificationEvent.toAdmins("ADMIN", "REFUND_FAILED", "Refund failed",
                "Refund " + r.getRefundReference() + " (Rs." + r.getAmount() + ") for booking " + r.getBookingReference()
                        + " failed: " + r.getFailureReason())
                .about("REFUND", r.getId()).with("screen", "admin-refunds").with("bookingId", r.getBookingId()));
    }

    private void student(Refund r, String type, String title, String body, boolean push) {
        NotificationEvent event = NotificationEvent.toUser(r.getUserId(), "USER", "BOOKING", type, title, body)
                .about("REFUND", r.getId()).with("screen", "refunds").with("refundId", r.getId())
                .with("bookingId", r.getBookingId());
        send(push ? event : event.inAppOnly());
    }

    private void vendor(Refund r, String type, String title, String body) {
        send(NotificationEvent.toUser(r.getVendorId(), "VENDOR", "BOOKING", type, title, body)
                .about("REFUND", r.getId()).with("screen", "vendor-refunds").with("refundId", r.getId())
                .with("bookingId", r.getBookingId()).inAppOnly());
    }

    private void send(NotificationEvent event) {
        try {
            notifications.send(event);
        } catch (RuntimeException ex) {
            log.warn("Could not queue {} notification: {}", event.type(), ex.getMessage());
        }
    }
}
