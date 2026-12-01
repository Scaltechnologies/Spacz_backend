-- Incharges: study hall staff a vendor (owner) creates. Their login (email/phone + PIN) is in auth-service
-- (account_id); here are who they are, whose staff they are (vendor_id) and where they may work.
CREATE TABLE incharges (
    id         BIGSERIAL PRIMARY KEY,
    account_id BIGINT       NOT NULL UNIQUE,
    vendor_id  BIGINT       NOT NULL,
    name       VARCHAR(120) NOT NULL,
    email      VARCHAR(254),
    phone      VARCHAR(20),
    status     VARCHAR(20)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL,
    version    BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_incharges_status CHECK (status IN ('ACTIVE', 'INACTIVE', 'REVOKED'))
);
CREATE INDEX idx_incharges_vendor ON incharges (vendor_id);

-- A whole study hall (floor_id NULL) or single floors of it.
CREATE TABLE incharge_assignments (
    id            BIGSERIAL PRIMARY KEY,
    incharge_id   BIGINT NOT NULL REFERENCES incharges (id) ON DELETE CASCADE,
    study_hall_id BIGINT NOT NULL REFERENCES study_halls (id) ON DELETE CASCADE,
    floor_id      BIGINT REFERENCES floors (id) ON DELETE CASCADE,
    CONSTRAINT uq_incharge_assignment UNIQUE (incharge_id, study_hall_id, floor_id)
);
CREATE INDEX idx_incharge_assignments_incharge ON incharge_assignments (incharge_id);
