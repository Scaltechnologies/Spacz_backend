-- Space categories (Study Halls, Libraries, Reading Rooms ...): managed by admins, shown as the
-- "Explore by space" row in the student app. Admins tag halls into categories; a hall can be in several.
CREATE TABLE categories (
    id            BIGSERIAL PRIMARY KEY,
    name          VARCHAR(60)  NOT NULL,
    description   VARCHAR(300),
    icon_url      VARCHAR(500),
    display_order INT          NOT NULL DEFAULT 0,
    active        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL
);
CREATE UNIQUE INDEX uq_categories_name ON categories (LOWER(name));

CREATE TABLE study_hall_categories (
    category_id   BIGINT NOT NULL REFERENCES categories (id) ON DELETE CASCADE,
    study_hall_id BIGINT NOT NULL REFERENCES study_halls (id) ON DELETE CASCADE,
    PRIMARY KEY (category_id, study_hall_id)
);
CREATE INDEX idx_study_hall_categories_hall ON study_hall_categories (study_hall_id);
