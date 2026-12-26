package com.spacz.studyhall.payment.gateway;

import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;

/** A refund as the gateway reports it. */
@Value
@Builder
public class GatewayRefund {

    public enum State {
        /** Accepted, the money is on its way: NOT refunded yet. */
        PENDING,
        /** The money was returned. */
        PROCESSED,
        /** The gateway will not return the money with this refund. */
        FAILED
    }

    /** null when the gateway refused to create it. */
    String gatewayRefundId;
    String gatewayPaymentId;
    /** The refund reference we sent along, if any. */
    String refundReference;
    State state;
    BigDecimal amount;
    String failureReason;
}
