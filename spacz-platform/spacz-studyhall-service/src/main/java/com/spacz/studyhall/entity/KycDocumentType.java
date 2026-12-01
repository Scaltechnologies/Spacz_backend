package com.spacz.studyhall.entity;

public enum KycDocumentType {
    PAN_CARD,
    AADHAAR,
    GST_CERTIFICATE,
    BUSINESS_PROOF,
    BANK_PROOF;

    /** At least one of these identity documents is required before KYC can be submitted. */
    public boolean isIdentity() {
        return this == PAN_CARD || this == AADHAAR;
    }
}
