package com.spacz.studyhall.incharge;

public enum InchargeStatus {
    /** Can log in and work. */
    ACTIVE,
    /** Deactivated by the owner; can be re-activated. */
    INACTIVE,
    /** Access revoked for good (the login is disabled and its email/phone released). */
    REVOKED
}
