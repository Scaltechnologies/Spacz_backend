package com.spacz.studyhall.refund;

public enum RefundSource {
    /** The student asked for it; an admin decides. */
    USER_REQUEST,
    /** Started by an admin for a cancelled booking. */
    ADMIN,
    /** Money that was captured but could not confirm a booking: always owed back in full, no approval needed. */
    SYSTEM
}
