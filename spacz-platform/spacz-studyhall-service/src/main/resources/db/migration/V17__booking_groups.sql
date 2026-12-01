-- Multi-seat bookings ("Select number of seats"): one booking per seat, created together in one
-- transaction and linked by group_reference. One payment pays the whole group. NULL = a single-seat booking.
-- Per-seat double-booking protection is unchanged (ex_bookings_seat_no_overlap applies to every row).
ALTER TABLE bookings ADD COLUMN group_reference VARCHAR(20);
CREATE INDEX idx_bookings_group_reference ON bookings (group_reference) WHERE group_reference IS NOT NULL;
