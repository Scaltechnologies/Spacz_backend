-- Seat membership transfers: a student asks to hand a confirmed booking to another registered student and the
-- hall accepts or rejects it. On acceptance only bookings.user_id changes (same booking ID, seat, dates, prices
-- and payments). Rows here are never deleted: the APPROVED rows of a booking, oldest first, are its permanent
-- ownership chain. Names / SPACZ IDs are snapshots taken when the request was made.
CREATE TABLE booking_transfers (
    id                     BIGSERIAL    PRIMARY KEY,
    transfer_reference     VARCHAR(20)  NOT NULL UNIQUE,
    booking_id             BIGINT       NOT NULL REFERENCES bookings (id),
    study_hall_id          BIGINT       NOT NULL REFERENCES study_halls (id),
    seat_id                BIGINT       NOT NULL REFERENCES seats (id),
    vendor_id              BIGINT       NOT NULL,
    original_user_id       BIGINT       NOT NULL,
    original_name          VARCHAR(120),
    original_display_name  VARCHAR(120),
    original_spacz_id      VARCHAR(10),
    recipient_user_id      BIGINT       NOT NULL,
    recipient_name         VARCHAR(120),
    recipient_display_name VARCHAR(120),
    recipient_spacz_id     VARCHAR(10)  NOT NULL,
    status                 VARCHAR(20)  NOT NULL,
    requested_at           TIMESTAMPTZ  NOT NULL,
    reviewed_at            TIMESTAMPTZ,
    reviewed_by_id         BIGINT,
    reviewed_by_role       VARCHAR(20),
    reviewed_by_name       VARCHAR(160),
    rejection_reason       VARCHAR(500),
    cancelled_at           TIMESTAMPTZ,
    created_at             TIMESTAMPTZ  NOT NULL,
    updated_at             TIMESTAMPTZ  NOT NULL,
    version                BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_booking_transfers_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    CONSTRAINT ck_booking_transfers_parties CHECK (original_user_id <> recipient_user_id),
    CONSTRAINT ck_booking_transfers_reviewer_role CHECK (reviewed_by_role IS NULL OR reviewed_by_role IN ('VENDOR', 'INCHARGE')),
    CONSTRAINT ck_booking_transfers_reviewed CHECK (status NOT IN ('APPROVED', 'REJECTED') OR reviewed_at IS NOT NULL)
);

-- At most one request waiting per booking (backstop for the row lock taken in the service).
CREATE UNIQUE INDEX uq_booking_transfers_one_pending ON booking_transfers (booking_id) WHERE status = 'PENDING';
CREATE INDEX idx_booking_transfers_booking ON booking_transfers (booking_id, requested_at, id);
CREATE INDEX idx_booking_transfers_vendor ON booking_transfers (vendor_id, status, requested_at DESC);
CREATE INDEX idx_booking_transfers_original ON booking_transfers (original_user_id, requested_at DESC);
CREATE INDEX idx_booking_transfers_recipient ON booking_transfers (recipient_user_id);
