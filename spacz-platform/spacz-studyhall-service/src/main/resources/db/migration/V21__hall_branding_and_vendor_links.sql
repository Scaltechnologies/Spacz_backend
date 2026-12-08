-- A hall's own profile picture (logo) and banner, managed by the partner at any time (not only at registration).
-- Stored like hall photos: '/api/studyhalls/media/<hallId>/<uuid>.jpg' paths, or external URLs. Additive only.
ALTER TABLE study_halls ADD COLUMN logo_url VARCHAR(500);
ALTER TABLE study_halls ADD COLUMN banner_url VARCHAR(500);

-- Public business links partners can show on their halls' pages.
ALTER TABLE vendor_profiles ADD COLUMN instagram_url VARCHAR(300);
ALTER TABLE vendor_profiles ADD COLUMN linkedin_url VARCHAR(300);
ALTER TABLE vendor_profiles ADD COLUMN website_url VARCHAR(300);
