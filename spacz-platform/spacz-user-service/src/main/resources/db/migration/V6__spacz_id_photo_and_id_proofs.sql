-- 1. Permanent public SPACZ ID for every student (what partners type to add a tenant; never the phone number).
--    "SPZ" + 7 Crockford base-32 characters of (profile id * A + B) mod 2^35. A is odd, so the mapping is a
--    bijection on ids below 2^35: every profile gets a different code with no retry loop. The same function is
--    implemented in com.spacz.user.support.SpaczIds; the two must stay identical.
ALTER TABLE user_profiles ADD COLUMN spacz_id VARCHAR(12);

CREATE FUNCTION pg_temp.spacz_public_id(pid BIGINT) RETURNS VARCHAR AS $$
DECLARE
    alphabet CONSTANT TEXT := '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
    x BIGINT := (pid * 166032283 + 625341585) % 34359738368;
    code TEXT := '';
BEGIN
    FOR i IN 1..7 LOOP
        code := substr(alphabet, (x % 32)::INT + 1, 1) || code;
        x := x / 32;
    END LOOP;
    RETURN 'SPZ' || code;
END;
$$ LANGUAGE plpgsql IMMUTABLE;

UPDATE user_profiles SET spacz_id = pg_temp.spacz_public_id(id) WHERE spacz_id IS NULL;

-- Nullable only for the moment between INSERT and the id-derived UPDATE in the same transaction.
CREATE UNIQUE INDEX uk_user_profiles_spacz_id ON user_profiles (spacz_id);

-- 2. More kinds of ID proof, and a review trail.
ALTER TABLE user_documents DROP CONSTRAINT ck_user_documents_type;
ALTER TABLE user_documents ADD CONSTRAINT ck_user_documents_type CHECK (document_type IN (
    'AADHAAR_FRONT', 'AADHAAR_BACK', 'PAN_CARD', 'DRIVING_LICENCE', 'PASSPORT', 'VOTER_ID', 'COLLEGE_ID'));
ALTER TABLE user_documents ADD COLUMN review_note VARCHAR(300);
ALTER TABLE user_documents ADD COLUMN reviewed_at TIMESTAMPTZ;
ALTER TABLE user_documents ADD COLUMN reviewed_by BIGINT;
