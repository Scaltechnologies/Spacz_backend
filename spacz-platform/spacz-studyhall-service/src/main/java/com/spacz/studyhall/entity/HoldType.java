package com.spacz.studyhall.entity;

/** Why a PENDING booking's seat is held, which decides how it is released. */
public enum HoldType {
    /** Choosing how to pay: released when {@code holdExpiresAt} passes. */
    CHECKOUT,
    /**
     * A gateway payment is open. Never released by the clock: the payment's own lifecycle asks the gateway for the
     * outcome first, then confirms the booking or releases the seat.
     */
    ONLINE_PAYMENT,
    /** Paying at the counter: released 15 minutes after Pay at Hall was chosen. */
    PAY_AT_HALL
}
