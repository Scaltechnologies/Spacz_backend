-- After an online payment that did not succeed, the seat is kept past its hold time until the gateway has confirmed
-- that no money is on its way (another method tried in the same checkout window, a late bank answer).
ALTER TABLE bookings ADD COLUMN payment_check_pending BOOLEAN NOT NULL DEFAULT FALSE;

-- Holds in progress at the moment of the upgrade.
UPDATE bookings b
SET payment_check_pending = TRUE
FROM payments p
JOIN bookings primary_booking ON primary_booking.id = p.booking_id
WHERE b.status = 'PENDING'
  AND p.payment_method = 'ONLINE'
  AND p.status IN ('FAILED', 'CANCELLED', 'EXPIRED')
  AND (b.id = p.booking_id OR (b.group_reference IS NOT NULL AND b.group_reference = primary_booking.group_reference));

CREATE INDEX idx_bookings_payment_check ON bookings (hold_expires_at) WHERE payment_check_pending AND status = 'PENDING';
