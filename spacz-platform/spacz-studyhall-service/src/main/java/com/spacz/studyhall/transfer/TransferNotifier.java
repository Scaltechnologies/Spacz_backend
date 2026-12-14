package com.spacz.studyhall.transfer;

import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.notify.NotificationEvent;
import com.spacz.studyhall.notify.Notifications;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Membership transfer notifications, through the existing notification pipeline (delivered after commit, so a
 * rolled-back transfer notifies nobody).
 */
@Component
@RequiredArgsConstructor
class TransferNotifier {

    private final Notifications notifications;

    void requested(BookingTransfer t) {
        Booking b = t.getBooking();
        String hall = b.getStudyHall().getName();
        String seat = b.getSeat().getSeatNumber();
        notifications.send(toStudent(t, t.getOriginalUserId(), "TRANSFER_REQUESTED", "Transfer request sent",
                "We asked " + hall + " to transfer seat " + seat + " to " + t.getRecipientDisplayName()
                        + ". The booking stays yours until the hall accepts.").inAppOnly());
        notifications.send(NotificationEvent.toUser(t.getVendorId(), "VENDOR", "REQUEST", "TRANSFER_REQUEST_RECEIVED",
                        "Membership transfer request",
                        t.getOriginalName() + " wants to transfer seat " + seat + " at " + hall + " ("
                                + b.getBookingReference() + ") to " + t.getRecipientName() + " ("
                                + t.getRecipientSpaczId() + ").")
                .about("BOOKING_TRANSFER", t.getId()).with("screen", "vendor-transfer").with("transferId", t.getId())
                .with("bookingId", b.getId()).with("studyHallId", t.getStudyHallId()));
    }

    void approved(BookingTransfer t) {
        Booking b = t.getBooking();
        String hall = b.getStudyHall().getName();
        String seat = b.getSeat().getSeatNumber();
        notifications.send(toStudent(t, t.getOriginalUserId(), "TRANSFER_APPROVED", "Transfer approved",
                "Seat " + seat + " at " + hall + " now belongs to " + t.getRecipientDisplayName()
                        + ". It no longer appears in your bookings."));
        notifications.send(NotificationEvent.toUser(t.getRecipientUserId(), "USER", "BOOKING", "MEMBERSHIP_TRANSFERRED_IN",
                        "A seat was transferred to you",
                        t.getOriginalDisplayName() + " transferred seat " + seat + " at " + hall
                                + " to you. Booking ref " + b.getBookingReference() + ".")
                .about("BOOKING", b.getId()).with("screen", "booking").with("bookingId", b.getId()));
    }

    void rejected(BookingTransfer t) {
        Booking b = t.getBooking();
        String reason = t.getRejectionReason() == null ? "" : " Reason: " + t.getRejectionReason();
        notifications.send(toStudent(t, t.getOriginalUserId(), "TRANSFER_REJECTED", "Transfer not approved",
                b.getStudyHall().getName() + " did not approve transferring seat " + b.getSeat().getSeatNumber()
                        + " to " + t.getRecipientDisplayName() + ". The booking is still yours." + reason));
    }

    void cancelled(BookingTransfer t) {
        Booking b = t.getBooking();
        notifications.send(toStudent(t, t.getOriginalUserId(), "TRANSFER_CANCELLED", "Transfer request cancelled",
                "You withdrew the request to transfer seat " + b.getSeat().getSeatNumber() + " at "
                        + b.getStudyHall().getName() + ". The booking is still yours.").inAppOnly());
        notifications.send(NotificationEvent.toUser(t.getVendorId(), "VENDOR", "REQUEST", "TRANSFER_REQUEST_WITHDRAWN",
                        "Transfer request withdrawn",
                        t.getOriginalName() + " withdrew the request to transfer seat " + b.getSeat().getSeatNumber()
                                + " (" + b.getBookingReference() + ").")
                .about("BOOKING_TRANSFER", t.getId()).with("screen", "vendor-transfer").with("transferId", t.getId())
                .inAppOnly());
    }

    private static NotificationEvent toStudent(BookingTransfer t, Long userId, String type, String title, String body) {
        return NotificationEvent.toUser(userId, "USER", "BOOKING", type, title, body)
                .about("BOOKING_TRANSFER", t.getId()).with("screen", "transfers").with("transferId", t.getId())
                .with("bookingId", t.getBooking().getId());
    }
}
