package com.spacz.studyhall.coupon;

public enum RedemptionStatus {
    /** Applied to a held, unpaid booking. Counts towards the limits only while that hold is alive. */
    RESERVED,
    /** The booking was confirmed: used for good (a later cancellation or refund does not give it back). */
    REDEEMED,
    /** Given back: the hold expired, the booking was cancelled before payment, or the coupon was removed. */
    RELEASED
}
