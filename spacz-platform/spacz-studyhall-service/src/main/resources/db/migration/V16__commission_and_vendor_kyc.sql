-- Per-vendor / per-hall commission (null = use the next level: hall -> vendor -> spacz.wallet.commission-percent).
ALTER TABLE vendor_profiles ADD COLUMN commission_percent NUMERIC(5, 2);
ALTER TABLE study_halls ADD COLUMN commission_percent NUMERIC(5, 2);

-- Vendor KYC: PENDING (nothing submitted yet), SUBMITTED, VERIFIED, REJECTED.
ALTER TABLE vendor_profiles ADD COLUMN kyc_status VARCHAR(20) NOT NULL DEFAULT 'PENDING';
ALTER TABLE vendor_profiles ADD COLUMN kyc_rejection_reason VARCHAR(500);
ALTER TABLE vendor_profiles ADD COLUMN kyc_submitted_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE vendor_profiles ADD COLUMN kyc_reviewed_at TIMESTAMP WITH TIME ZONE;

-- One current file per document type; files are private (never served publicly).
CREATE TABLE vendor_kyc_documents (
    id                BIGSERIAL PRIMARY KEY,
    vendor_id         BIGINT       NOT NULL,
    document_type     VARCHAR(30)  NOT NULL,
    document_number   VARCHAR(40),
    storage_key       VARCHAR(300) NOT NULL,
    content_type      VARCHAR(60)  NOT NULL,
    size_bytes        BIGINT       NOT NULL,
    original_filename VARCHAR(255),
    uploaded_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_vendor_kyc_document UNIQUE (vendor_id, document_type)
);
CREATE INDEX idx_vendor_kyc_documents_vendor ON vendor_kyc_documents (vendor_id);
