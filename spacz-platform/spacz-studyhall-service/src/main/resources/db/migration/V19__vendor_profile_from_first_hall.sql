-- Partners who signed up with only a name and email/phone entered their address and contact details in the
-- hall wizard, which stored them on the study hall only, so their profile showed them as "Not added".
-- Fill the profile fields that are still EMPTY from the partner's oldest hall. Values already in a profile are
-- never changed, and updated_at / version are left alone (this is a backfill, not an edit by the partner).
-- New halls do the same in the application (VendorProfile.fillBlanksFrom).
UPDATE vendor_profiles v
SET address_line = COALESCE(NULLIF(TRIM(v.address_line), ''), NULLIF(TRIM(h.address_line), '')),
    city         = COALESCE(NULLIF(TRIM(v.city), ''),         NULLIF(TRIM(h.city), '')),
    state        = COALESCE(NULLIF(TRIM(v.state), ''),        NULLIF(TRIM(h.state), '')),
    pincode      = COALESCE(NULLIF(TRIM(v.pincode), ''),      NULLIF(TRIM(h.pincode), '')),
    phone        = COALESCE(NULLIF(TRIM(v.phone), ''),        NULLIF(TRIM(h.contact_phone), '')),
    email        = COALESCE(NULLIF(TRIM(v.email), ''),        NULLIF(TRIM(h.contact_email), ''))
FROM (SELECT DISTINCT ON (vendor_profile_id) vendor_profile_id, address_line, city, state, pincode, contact_phone,
                                             contact_email
      FROM study_halls
      ORDER BY vendor_profile_id, created_at, id) h
WHERE h.vendor_profile_id = v.id
  AND (NULLIF(TRIM(v.address_line), '') IS NULL OR NULLIF(TRIM(v.city), '') IS NULL OR NULLIF(TRIM(v.state), '') IS NULL
    OR NULLIF(TRIM(v.pincode), '') IS NULL OR NULLIF(TRIM(v.phone), '') IS NULL OR NULLIF(TRIM(v.email), '') IS NULL);
