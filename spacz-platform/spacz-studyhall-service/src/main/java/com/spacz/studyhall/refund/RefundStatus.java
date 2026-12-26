package com.spacz.studyhall.refund;

/**
 * <pre>
 * REQUESTED -> PENDING (approved with an amount) -> PROCESSING (handed to the gateway) -> SUCCESSFUL | FAILED
 * REQUESTED -> REJECTED
 * FAILED    -> PENDING (an admin retries) | SUCCESSFUL (the gateway reports it went through after all)
 * </pre>
 */
public enum RefundStatus {
    REQUESTED, PENDING, PROCESSING, SUCCESSFUL, FAILED, REJECTED;

    public boolean canBecome(RefundStatus next) {
        return switch (this) {
            case REQUESTED -> next == PENDING || next == REJECTED;
            case PENDING -> next == PROCESSING || next == SUCCESSFUL;
            case PROCESSING -> next == SUCCESSFUL || next == FAILED;
            case FAILED -> next == PENDING || next == SUCCESSFUL;
            case SUCCESSFUL, REJECTED -> false;
        };
    }
}
