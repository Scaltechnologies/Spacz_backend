-- 4-digit PIN login for student and vendor accounts (BCrypt hash, never the PIN itself).
-- Separate from password_hash so existing password and OTP logins keep working unchanged.
ALTER TABLE user_accounts ADD COLUMN pin_hash VARCHAR(100);
