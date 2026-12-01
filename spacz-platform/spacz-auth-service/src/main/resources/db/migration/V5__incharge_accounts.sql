-- Incharge accounts: staff logins a vendor (owner) creates for its study halls. They sign in with a 4-digit PIN,
-- carry the owner's id in their tokens and can never register themselves.
ALTER TABLE user_accounts DROP CONSTRAINT ck_user_accounts_role;
ALTER TABLE user_accounts ADD CONSTRAINT ck_user_accounts_role CHECK (role IN ('ADMIN', 'USER', 'VENDOR', 'INCHARGE'));

ALTER TABLE user_accounts ADD COLUMN owner_account_id BIGINT REFERENCES user_accounts (id);
-- an INCHARGE always belongs to an owner, and only an INCHARGE has one
ALTER TABLE user_accounts ADD CONSTRAINT ck_user_accounts_owner
    CHECK ((role = 'INCHARGE') = (owner_account_id IS NOT NULL));
CREATE INDEX idx_user_accounts_owner ON user_accounts (owner_account_id);
