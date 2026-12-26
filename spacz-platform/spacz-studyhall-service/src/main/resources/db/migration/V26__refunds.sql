-- Refunds as records of their own. Cancelling a booking never refunds anything by itself: a refund is requested (or
-- started by an admin / by the system for money that could not confirm a booking), approved with an amount, and only
-- then executed at the gateway, each step separately and with its own history row.
CREATE TABLE payment_refunds (
    id                  BIGSERIAL     PRIMARY KEY,
    refund_reference    VARCHAR(20)   NOT NULL,
    payment_id          BIGINT        NOT NULL REFERENCES payments (id),
    booking_id          BIGINT        NOT NULL REFERENCES bookings (id),
    booking_reference   VARCHAR(20)   NOT NULL,
    user_id             BIGINT        NOT NULL,
    vendor_id           BIGINT        NOT NULL,
    study_hall_id       BIGINT        NOT NULL,
    source              VARCHAR(20)   NOT NULL,
    status              VARCHAR(20)   NOT NULL,
    paid_amount         NUMERIC(12,2) NOT NULL,
    max_amount          NUMERIC(12,2) NOT NULL,
    amount              NUMERIC(12,2),
    currency            VARCHAR(3)    NOT NULL DEFAULT 'INR',
    reason              VARCHAR(500),
    admin_note          VARCHAR(500),
    rejection_reason    VARCHAR(500),
    failure_reason      VARCHAR(500),
    gateway_payment_id  VARCHAR(100),
    gateway_refund_id   VARCHAR(100),
    attempt_count       INTEGER       NOT NULL DEFAULT 0,
    next_check_at       TIMESTAMPTZ,
    requested_by        BIGINT,
    approved_by         BIGINT,
    rejected_by         BIGINT,
    requested_at        TIMESTAMPTZ   NOT NULL,
    approved_at         TIMESTAMPTZ,
    processing_at       TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    rejected_at         TIMESTAMPTZ,
    failed_at           TIMESTAMPTZ,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version             BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_payment_refunds_reference UNIQUE (refund_reference),
    CONSTRAINT ck_payment_refunds_status CHECK (status IN ('REQUESTED', 'PENDING', 'PROCESSING', 'SUCCESSFUL', 'FAILED', 'REJECTED')),
    CONSTRAINT ck_payment_refunds_source CHECK (source IN ('USER_REQUEST', 'ADMIN', 'SYSTEM')),
    CONSTRAINT ck_payment_refunds_amount CHECK (max_amount > 0 AND max_amount <= paid_amount
        AND (amount IS NULL OR (amount > 0 AND amount <= max_amount))),
    -- Money can only be on its way (or back) for an approved amount.
    CONSTRAINT ck_payment_refunds_approved CHECK (status IN ('REQUESTED', 'REJECTED') OR amount IS NOT NULL)
);
-- A booking is refunded at most once per payment. A rejected request does not block an admin from refunding later.
CREATE UNIQUE INDEX uq_payment_refunds_one_per_booking ON payment_refunds (payment_id, booking_id) WHERE status <> 'REJECTED';
CREATE UNIQUE INDEX uq_payment_refunds_gateway_id ON payment_refunds (gateway_refund_id) WHERE gateway_refund_id IS NOT NULL;
CREATE INDEX idx_payment_refunds_status ON payment_refunds (status, requested_at DESC);
CREATE INDEX idx_payment_refunds_due ON payment_refunds (next_check_at) WHERE status IN ('PENDING', 'PROCESSING');
CREATE INDEX idx_payment_refunds_user ON payment_refunds (user_id, requested_at DESC);
CREATE INDEX idx_payment_refunds_vendor ON payment_refunds (vendor_id, requested_at DESC);
CREATE INDEX idx_payment_refunds_booking ON payment_refunds (booking_id);

-- Append-only: who did what to a refund, and when.
CREATE TABLE payment_refund_events (
    id           BIGSERIAL    PRIMARY KEY,
    refund_id    BIGINT       NOT NULL REFERENCES payment_refunds (id),
    from_status  VARCHAR(20),
    to_status    VARCHAR(20)  NOT NULL,
    actor_type   VARCHAR(20)  NOT NULL,
    actor_id     BIGINT,
    note         VARCHAR(500),
    created_at   TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_payment_refund_events_refund ON payment_refund_events (refund_id, created_at, id);

ALTER TABLE payments ADD COLUMN refunded_amount NUMERIC(12,2) NOT NULL DEFAULT 0;
UPDATE payments SET refunded_amount = final_amount WHERE status = 'REFUNDED';
ALTER TABLE payments ADD CONSTRAINT ck_payments_refunded_amount CHECK (refunded_amount >= 0 AND refunded_amount <= final_amount);

-- The ledger and the wallet allowed one refund row per payment, always the full amount. A payment for several seats
-- can now be refunded seat by seat, so refund rows are unique per refund instead. (Every existing row keeps its data.)
ALTER TABLE payment_transactions ADD COLUMN refund_id BIGINT REFERENCES payment_refunds (id);
ALTER TABLE vendor_wallet_entries ADD COLUMN refund_id BIGINT REFERENCES payment_refunds (id);

-- Existing system refunds (captured money that could not confirm a booking) become refund records.
INSERT INTO payment_refunds (refund_reference, payment_id, booking_id, booking_reference, user_id, vendor_id,
                             study_hall_id, source, status, paid_amount, max_amount, amount, currency, reason,
                             gateway_payment_id, gateway_refund_id, next_check_at, requested_at, approved_at,
                             processing_at, completed_at, created_at)
SELECT 'RFD-P' || lpad(p.id::text, 14, '0'), p.id, p.booking_id, p.booking_reference, p.user_id, p.vendor_id,
       p.study_hall_id, 'SYSTEM', CASE WHEN p.status = 'REFUNDED' THEN 'SUCCESSFUL' ELSE 'PENDING' END,
       p.final_amount, p.final_amount, p.final_amount, p.currency, p.failure_reason,
       (SELECT a.gateway_payment_id FROM payment_attempts a
        WHERE a.payment_id = p.id AND a.status = 'SUCCESS' ORDER BY a.attempt_number DESC LIMIT 1),
       p.gateway_refund_id, CASE WHEN p.status = 'REFUNDED' THEN NULL ELSE now() END,
       COALESCE(t.occurred_at, p.updated_at), COALESCE(t.occurred_at, p.updated_at), p.refunded_at, p.refunded_at,
       COALESCE(t.occurred_at, p.updated_at)
FROM payments p
LEFT JOIN payment_transactions t ON t.payment_id = p.id AND t.type = 'REFUND'
WHERE p.status IN ('REFUND_PENDING', 'REFUNDED');

INSERT INTO payment_refund_events (refund_id, from_status, to_status, actor_type, note, created_at)
SELECT id, NULL, status, 'SYSTEM', 'Recorded when refund records were introduced', requested_at FROM payment_refunds;

UPDATE payment_transactions t SET refund_id = r.id FROM payment_refunds r WHERE r.payment_id = t.payment_id AND t.type = 'REFUND';
UPDATE vendor_wallet_entries w SET refund_id = r.id FROM payment_refunds r WHERE r.payment_id = w.payment_id AND w.type = 'BOOKING_REFUND';

ALTER TABLE payment_transactions DROP CONSTRAINT uk_txn_payment_type;
CREATE UNIQUE INDEX uq_txn_one_payment ON payment_transactions (payment_id) WHERE type = 'PAYMENT';
ALTER TABLE payment_transactions ADD CONSTRAINT uk_txn_refund UNIQUE (refund_id);

ALTER TABLE vendor_wallet_entries DROP CONSTRAINT uk_wallet_entry_payment;
CREATE UNIQUE INDEX uq_wallet_entry_payment ON vendor_wallet_entries (payment_id, type) WHERE type <> 'BOOKING_REFUND';
ALTER TABLE vendor_wallet_entries ADD CONSTRAINT uk_wallet_entry_refund UNIQUE (refund_id);
