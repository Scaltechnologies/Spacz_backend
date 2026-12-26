-- May a coupon be used together with this automatic offer? Off until an admin explicitly allows it, also for the
-- offers that already exist.
ALTER TABLE offers ADD COLUMN coupon_stacking_allowed BOOLEAN NOT NULL DEFAULT FALSE;
