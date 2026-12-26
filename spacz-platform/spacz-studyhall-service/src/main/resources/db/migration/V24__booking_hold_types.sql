-- Why a PENDING booking's seat is held decides how it is released:
--   CHECKOUT        the student is choosing how to pay; released when hold_expires_at passes
--   ONLINE_PAYMENT  a gateway payment is open; NEVER released by the clock. The payment's own lifecycle asks the
--                   gateway for the outcome first, then confirms the booking or releases the seat
--   PAY_AT_HALL     the student pays at the counter; released exactly 15 minutes (spacz.payment.pay-at-hall.session-ttl)
--                   after Pay at Hall was chosen
ALTER TABLE bookings ADD COLUMN hold_type VARCHAR(20) NOT NULL DEFAULT 'CHECKOUT';
ALTER TABLE bookings ADD CONSTRAINT ck_bookings_hold_type CHECK (hold_type IN ('CHECKOUT', 'ONLINE_PAYMENT', 'PAY_AT_HALL'));

-- Holds in progress at the moment of the upgrade (a group's payment is attached to its oldest booking).
UPDATE bookings b
SET hold_type = CASE WHEN p.payment_method = 'ONLINE' THEN 'ONLINE_PAYMENT' ELSE 'PAY_AT_HALL' END
FROM payments p
JOIN bookings primary_booking ON primary_booking.id = p.booking_id
WHERE b.status = 'PENDING'
  AND p.status IN ('CREATED', 'PENDING', 'PROCESSING', 'AWAITING_VENDOR_CONFIRMATION')
  AND (b.id = p.booking_id OR (b.group_reference IS NOT NULL AND b.group_reference = primary_booking.group_reference));
