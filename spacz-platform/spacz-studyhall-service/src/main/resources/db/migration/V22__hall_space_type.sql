-- The kind of space a partner says their hall is (Study Hall, Library ...). It is one of the admin-managed
-- categories; the hall is also tagged into that category so "Explore by space" finds it. Admins can still
-- tag a hall into more categories.
ALTER TABLE study_halls
    ADD COLUMN space_category_id BIGINT REFERENCES categories (id) ON DELETE SET NULL;
CREATE INDEX idx_study_halls_space_category ON study_halls (space_category_id);

-- The standard kinds, so partners have something to pick from. Admins can rename, reorder, hide or delete
-- them, and add icons. Skipped when a category of that name already exists.
INSERT INTO categories (name, description, display_order, active, created_at, updated_at)
SELECT v.name, v.description, v.display_order, TRUE, NOW(), NOW()
FROM (VALUES
          ('Study Halls', 'Dedicated desks for self-study', 10),
          ('Libraries', 'Libraries with reading desks', 20),
          ('Reading Rooms', 'Quiet rooms for reading and revision', 30),
          ('Study Cafés', 'Cafés set up for studying', 40),
          ('Co-working', 'Shared workspaces', 50),
          ('Coaching Centres', 'Coaching institutes with study seats', 60)
     ) AS v (name, description, display_order)
WHERE NOT EXISTS (SELECT 1 FROM categories c WHERE LOWER(c.name) = LOWER(v.name));
