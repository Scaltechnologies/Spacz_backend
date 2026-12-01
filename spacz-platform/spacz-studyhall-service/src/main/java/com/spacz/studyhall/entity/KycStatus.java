package com.spacz.studyhall.entity;

/** A vendor's KYC: PENDING (nothing submitted yet), SUBMITTED (waiting for admin review), VERIFIED, REJECTED. */
public enum KycStatus {
    PENDING,
    SUBMITTED,
    VERIFIED,
    REJECTED
}
