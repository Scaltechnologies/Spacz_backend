-- Coupons: codes a student enters at checkout. (Admin "offers" are automatic discounts and stay in admin-service.)
-- They live here, next to bookings and payments, so usage limits, the booking's price and the payment outcome
-- change in one local transaction. admin-service manages them through /internal/coupons.
CREATE TABLE coupons (
    id                  BIGSERIAL     PRIMARY KEY,
    code                VARCHAR(30)   NOT NULL,
    title               VARCHAR(120)  NOT NULL,
    description         VARCHAR(1000),
    discount_type       VARCHAR(20)   NOT NULL,
    discount_value      NUMERIC(10,2) NOT NULL,
    max_discount        NUMERIC(10,2),
    min_booking_amount  NUMERIC(12,2),
    starts_at           TIMESTAMPTZ   NOT NULL,
    expires_at          TIMESTAMPTZ   NOT NULL,
    total_usage_limit   INTEGER,
    per_user_limit      INTEGER,
    applicable_plan     VARCHAR(10),
    all_halls           BOOLEAN       NOT NULL DEFAULT TRUE,
    active              BOOLEAN       NOT NULL DEFAULT TRUE,
    archived            BOOLEAN       NOT NULL DEFAULT FALSE,
    created_by          BIGINT,
    updated_by          BIGINT,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version             BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_coupons_code UNIQUE (code),
    CONSTRAINT ck_coupons_code_upper CHECK (code = upper(code)),
    CONSTRAINT ck_coupons_type CHECK (discount_type IN ('PERCENTAGE', 'FIXED')),
    CONSTRAINT ck_coupons_value CHECK (discount_value > 0 AND (discount_type <> 'PERCENTAGE' OR discount_value <= 100)),
    CONSTRAINT ck_coupons_amounts CHECK ((max_discount IS NULL OR max_discount > 0)
        AND (min_booking_amount IS NULL OR min_booking_amount >= 0)),
    CONSTRAINT ck_coupons_window CHECK (expires_at > starts_at),
    CONSTRAINT ck_coupons_limits CHECK ((total_usage_limit IS NULL OR total_usage_limit > 0)
        AND (per_user_limit IS NULL OR per_user_limit > 0)),
    CONSTRAINT ck_coupons_plan CHECK (applicable_plan IS NULL OR applicable_plan IN ('DAILY', 'MONTHLY'))
);
CREATE INDEX idx_coupons_live ON coupons (active, archived, expires_at);

-- The halls a coupon is limited to (only when all_halls = false).
CREATE TABLE coupon_halls (
    coupon_id      BIGINT NOT NULL REFERENCES coupons (id),
    study_hall_id  BIGINT NOT NULL REFERENCES study_halls (id),
    PRIMARY KEY (coupon_id, study_hall_id)
);
CREATE INDEX idx_coupon_halls_hall ON coupon_halls (study_hall_id);

-- One row per use of a coupon on a booking (for a multi-seat booking: on its primary booking, for the whole group).
--   RESERVED  applied to a held, unpaid booking: counts towards the limits only while that hold is alive
--   REDEEMED  the booking was confirmed: used for good
--   RELEASED  the hold expired, the booking was cancelled before payment, or the coupon was removed
CREATE TABLE coupon_redemptions (
    id               BIGSERIAL     PRIMARY KEY,
    coupon_id        BIGINT        NOT NULL REFERENCES coupons (id),
    coupon_code      VARCHAR(30)   NOT NULL,
    booking_id       BIGINT        NOT NULL REFERENCES bookings (id),
    user_id          BIGINT        NOT NULL,
    study_hall_id    BIGINT        NOT NULL REFERENCES study_halls (id),
    vendor_id        BIGINT        NOT NULL,
    original_amount  NUMERIC(12,2) NOT NULL,
    discount_amount  NUMERIC(12,2) NOT NULL,
    final_amount     NUMERIC(12,2) NOT NULL,
    status           VARCHAR(20)   NOT NULL,
    payment_id       BIGINT        REFERENCES payments (id),
    reserved_at      TIMESTAMPTZ   NOT NULL,
    redeemed_at      TIMESTAMPTZ,
    released_at      TIMESTAMPTZ,
    release_reason   VARCHAR(255),
    version          BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ck_coupon_redemptions_status CHECK (status IN ('RESERVED', 'REDEEMED', 'RELEASED')),
    CONSTRAINT ck_coupon_redemptions_amount CHECK (discount_amount > 0)
);
-- A booking carries at most one coupon, and uses it at most once.
CREATE UNIQUE INDEX uq_coupon_redemptions_one_per_booking ON coupon_redemptions (booking_id)
    WHERE status IN ('RESERVED', 'REDEEMED');
CREATE INDEX idx_coupon_redemptions_coupon ON coupon_redemptions (coupon_id, status);
CREATE INDEX idx_coupon_redemptions_user ON coupon_redemptions (user_id, coupon_id, status);
CREATE INDEX idx_coupon_redemptions_vendor ON coupon_redemptions (vendor_id, status, redeemed_at DESC);

-- coupon_discount is the part of discount_amount that came from the coupon (the rest is the automatic offer).
ALTER TABLE bookings ADD COLUMN coupon_id       BIGINT REFERENCES coupons (id);
ALTER TABLE bookings ADD COLUMN coupon_code     VARCHAR(30);
ALTER TABLE bookings ADD COLUMN coupon_discount NUMERIC(12,2) NOT NULL DEFAULT 0;
ALTER TABLE bookings ADD CONSTRAINT ck_bookings_coupon_discount
    CHECK (coupon_discount >= 0 AND coupon_discount <= discount_amount);
