-- Cancellation and refund rules, set by an admin. Append-only: a change adds a row, and a cancelled booking is judged
-- by the row that was in force when it was cancelled, so tightening a rule never takes back what a student was told.
CREATE TABLE cancellation_policies (
    id                            BIGSERIAL    PRIMARY KEY,
    student_cancellation_enabled  BOOLEAN      NOT NULL,
    cancel_min_notice_hours       INTEGER      NOT NULL,
    refund_requests_enabled       BOOLEAN      NOT NULL,
    refund_min_notice_hours       INTEGER      NOT NULL,
    refund_request_window_days    INTEGER,
    effective_from                TIMESTAMPTZ  NOT NULL,
    created_by                    BIGINT,
    CONSTRAINT ck_cancellation_policies_notice CHECK (cancel_min_notice_hours BETWEEN 0 AND 2160
        AND refund_min_notice_hours BETWEEN 0 AND 2160),
    CONSTRAINT ck_cancellation_policies_window CHECK (refund_request_window_days IS NULL
        OR refund_request_window_days BETWEEN 1 AND 365)
);
CREATE INDEX idx_cancellation_policies_effective ON cancellation_policies (effective_from DESC, id DESC);

-- What applied before the rules could be configured: cancel any time before the start date, ask for a refund any time.
INSERT INTO cancellation_policies (student_cancellation_enabled, cancel_min_notice_hours, refund_requests_enabled,
                                   refund_min_notice_hours, refund_request_window_days, effective_from)
VALUES (TRUE, 0, TRUE, 0, NULL, TIMESTAMPTZ '2000-01-01 00:00:00+00');

-- A coupon is combined with an automatic offer only when an admin allowed it for that offer. Adding or removing a
-- coupon can therefore change which offer applies; these columns keep the other one, so removing the coupon restores
-- the price the student was first shown. NULL on existing bookings: no offer allowed stacking before.
ALTER TABLE bookings ADD COLUMN alternate_offer_id       BIGINT;
ALTER TABLE bookings ADD COLUMN alternate_offer_title    VARCHAR(120);
ALTER TABLE bookings ADD COLUMN alternate_offer_discount NUMERIC(12,2) NOT NULL DEFAULT 0;
ALTER TABLE bookings ADD CONSTRAINT ck_bookings_alternate_offer
    CHECK (alternate_offer_discount >= 0 AND alternate_offer_discount <= base_amount);
