package com.spacz.studyhall.transfer;

/** Lifecycle of a membership transfer request. Only PENDING requests change; the other three are final. */
public enum TransferStatus {
    /** Waiting for the hall (owner or incharge) to accept or reject it. */
    PENDING,
    /** Accepted: the booking now belongs to the recipient. */
    APPROVED,
    /** Declined by the hall; the booking stayed with the original holder. */
    REJECTED,
    /** Withdrawn by the original holder before the hall decided. */
    CANCELLED
}
