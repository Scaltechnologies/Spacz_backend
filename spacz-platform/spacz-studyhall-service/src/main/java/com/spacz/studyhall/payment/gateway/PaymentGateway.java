package com.spacz.studyhall.payment.gateway;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Provider-agnostic seam for payment gateway operations. Controllers and PaymentServiceImpl depend
 * only on this interface: no Razorpay-specific type or call ever appears outside {@link RazorpayGateway}.
 */
public interface PaymentGateway {

    String getProviderName();

    /** Public key handed to the frontend so it can open the checkout widget, never the secret. */
    String getPublicKeyId();

    GatewayOrder createOrder(CreateOrderCommand command);

    /** Cryptographic proof that a given (orderId, paymentId) pair was genuinely signed by the gateway. */
    boolean verifyCheckoutSignature(String gatewayOrderId, String gatewayPaymentId, String signature);

    /** Reconciliation / defense-in-depth: asks the gateway directly for the current truth on an order. */
    GatewayStatusResult fetchOrderStatus(String gatewayOrderId);

    /** Verifies the webhook body's HMAC signature and parses it only if valid. */
    WebhookVerificationResult verifyAndParseWebhook(String rawBody, String signatureHeader);

    /**
     * The refund the gateway already has for our {@code refundReference}, a live one before a failed one. Always asked
     * before {@link #createRefund}, so a refund whose response got lost is found instead of repeated. With
     * {@code wholeAmount} (this refund returns the whole payment), a live refund of that amount counts too, whoever
     * created it: the money is already going back.
     */
    Optional<GatewayRefund> findRefund(String gatewayPaymentId, String refundReference, BigDecimal wholeAmount);

    /**
     * Creates a refund; {@code amount} null = the full captured amount. A definite refusal is returned as FAILED;
     * when the outcome is unknown (timeout, gateway down) it throws, and the caller must look again later.
     *
     * @param idempotencyKey one per try: the same key never creates a second refund
     */
    GatewayRefund createRefund(String gatewayPaymentId, BigDecimal amount, String refundReference, String idempotencyKey);
}
