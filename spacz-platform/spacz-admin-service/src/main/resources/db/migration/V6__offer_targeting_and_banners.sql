-- Targeted offers: ALL_USERS (default, as before), STUDY_HALLS, USERS or VENDORS + the targeted IDs.
ALTER TABLE offers ADD COLUMN target_type VARCHAR(20) NOT NULL DEFAULT 'ALL_USERS';
CREATE TABLE offer_targets (
    offer_id  BIGINT NOT NULL REFERENCES offers (id) ON DELETE CASCADE,
    target_id BIGINT NOT NULL,
    PRIMARY KEY (offer_id, target_id)
);

-- Banners shown in the student app. Admin banners are APPROVED; vendor banners start PENDING.
CREATE TABLE banners (
    id                     BIGSERIAL PRIMARY KEY,
    title                  VARCHAR(120) NOT NULL,
    description            VARCHAR(500),
    image_url              VARCHAR(500) NOT NULL,
    audience               VARCHAR(20)  NOT NULL DEFAULT 'ALL_USERS',
    start_at               TIMESTAMP WITH TIME ZONE NOT NULL,
    end_at                 TIMESTAMP WITH TIME ZONE NOT NULL,
    active                 BOOLEAN      NOT NULL DEFAULT TRUE,
    display_order          INTEGER      NOT NULL DEFAULT 0,
    status                 VARCHAR(20)  NOT NULL DEFAULT 'APPROVED',
    rejection_reason       VARCHAR(500),
    submitted_by_vendor_id BIGINT,
    created_by             BIGINT,
    created_at             TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at             TIMESTAMP WITH TIME ZONE NOT NULL,
    version                BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_banners_window CHECK (end_at > start_at)
);
CREATE TABLE banner_study_halls (
    banner_id     BIGINT NOT NULL REFERENCES banners (id) ON DELETE CASCADE,
    study_hall_id BIGINT NOT NULL,
    PRIMARY KEY (banner_id, study_hall_id)
);
CREATE INDEX idx_banners_live ON banners (status, active, start_at, end_at);
CREATE INDEX idx_banners_vendor ON banners (submitted_by_vendor_id);
