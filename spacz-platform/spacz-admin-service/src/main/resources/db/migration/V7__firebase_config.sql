-- Firebase settings an ADMIN manages from the admin panel (one row for the whole platform):
--   * the project ID, used by auth-service to verify Firebase Phone Auth ID tokens (OTP login, forgot PIN);
--   * the Firebase client config the apps and the admin panel initialise the Firebase SDK with (public values);
--   * the service-account key notification-service sends FCM pushes with. AES-256-GCM ciphertext
--     (SecretEncryptionService), never plaintext.
CREATE TABLE firebase_configs (
    id                          BIGSERIAL    PRIMARY KEY,
    singleton                   BOOLEAN      NOT NULL DEFAULT TRUE,
    project_id                  VARCHAR(100) NOT NULL,
    web_api_key                 VARCHAR(200),
    auth_domain                 VARCHAR(200),
    storage_bucket              VARCHAR(200),
    messaging_sender_id         VARCHAR(50),
    web_app_id                  VARCHAR(200),
    android_app_id              VARCHAR(200),
    ios_app_id                  VARCHAR(200),
    web_vapid_key               VARCHAR(200),
    service_account_encrypted   TEXT,
    service_account_email       VARCHAR(254),
    service_account_project_id  VARCHAR(100),
    service_account_key_id      VARCHAR(100),
    phone_auth_enabled          BOOLEAN      NOT NULL DEFAULT TRUE,
    push_enabled                BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by                  BIGINT,
    created_at                  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at                  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_firebase_configs_singleton UNIQUE (singleton),
    CONSTRAINT ck_firebase_configs_singleton CHECK (singleton)
);
