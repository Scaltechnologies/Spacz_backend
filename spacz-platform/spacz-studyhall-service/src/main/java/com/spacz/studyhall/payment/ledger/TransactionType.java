package com.spacz.studyhall.payment.ledger;

public enum TransactionType {
    /** Money received from the student: a Razorpay capture or a vendor-confirmed Pay-at-Hall collection. */
    PAYMENT,
    /** Money returned to the student (the whole payment, or the approved part of it). */
    REFUND
}
