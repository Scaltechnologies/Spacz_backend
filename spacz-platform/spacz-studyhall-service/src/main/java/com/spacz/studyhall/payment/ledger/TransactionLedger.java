package com.spacz.studyhall.payment.ledger;

import com.spacz.studyhall.payment.entity.Payment;
import com.spacz.studyhall.payment.entity.PaymentAttempt;
import com.spacz.studyhall.refund.Refund;
import com.spacz.studyhall.wallet.service.WalletLedger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;

/**
 * Writes the money ledger. Called only by PaymentServiceImpl and RefundService, inside their transaction and under the payment
 * row lock, so a ledger row commits together with the payment status change it records. Every method is
 * idempotent: one PAYMENT row per payment and one REFUND row per refund; an existing row is returned, never duplicated.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransactionLedger {

    private static final char[] ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PaymentTransactionRepository repository;
    private final WalletLedger walletLedger;
    private final Clock clock;

    /**
     * Money was received for this payment.
     *
     * @param capturedAttempt     the Razorpay attempt that captured it (null for Pay at Hall)
     * @param collectedByVendorId Pay at Hall: the vendor who confirmed the collection
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentTransaction recordPaymentReceived(Payment payment, PaymentAttempt capturedAttempt,
                                                    Long collectedByVendorId) {
        return repository.findByPaymentIdAndType(payment.getId(), TransactionType.PAYMENT).orElseGet(() -> {
            Instant now = clock.instant();
            PaymentTransaction txn = repository.save(
                    withGateway(base(payment, TransactionType.PAYMENT, TransactionStatus.SUCCESS, now), capturedAttempt)
                            .collectedByVendorId(collectedByVendorId)
                            .description(payment.getDescription())
                            .completedAt(now)
                            .build());
            log.info("Ledger {}: PAYMENT {} {} for payment {} (booking {})", txn.getTransactionReference(),
                    txn.getAmount(), txn.getPaymentMethod(), payment.getId(), payment.getBookingId());
            walletLedger.onPaymentReceived(payment);
            return txn;
        });
    }

    /** A refund of (part of) this payment was approved: the money is owed back. The gateway completes it later. */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentTransaction recordRefundInitiated(Payment payment, Refund refund, PaymentAttempt capturedAttempt) {
        return repository.findByRefundId(refund.getId()).orElseGet(() -> {
            BigDecimal owedBefore = repository.findByPaymentIdAndTypeOrderByIdAsc(payment.getId(), TransactionType.REFUND)
                    .stream().map(PaymentTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            PaymentTransaction txn = repository.save(
                    withGateway(base(payment, TransactionType.REFUND, TransactionStatus.PENDING, clock.instant()),
                            capturedAttempt)
                            .refundId(refund.getId())
                            .bookingId(refund.getBookingId())
                            .bookingReference(refund.getBookingReference())
                            .amount(refund.getAmount())
                            .description(truncate(refund.getReason()))
                            .build());
            log.info("Ledger {}: REFUND {} initiated for payment {}", txn.getTransactionReference(), txn.getAmount(),
                    payment.getId());
            walletLedger.onRefundInitiated(payment, refund, owedBefore);
            return txn;
        });
    }

    /** The gateway returned the money. Creates the REFUND row first if it is missing. */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentTransaction recordRefundCompleted(Payment payment, Refund refund, PaymentAttempt capturedAttempt) {
        PaymentTransaction txn = recordRefundInitiated(payment, refund, capturedAttempt);
        if (txn.getStatus() != TransactionStatus.SUCCESS) {
            txn.setStatus(TransactionStatus.SUCCESS);
            txn.setGatewayRefundId(refund.getGatewayRefundId());
            txn.setCompletedAt(refund.getCompletedAt() != null ? refund.getCompletedAt() : clock.instant());
            repository.save(txn);
        }
        return txn;
    }

    private static PaymentTransaction.PaymentTransactionBuilder base(Payment payment, TransactionType type,
                                                                     TransactionStatus status, Instant occurredAt) {
        return PaymentTransaction.builder()
                .transactionReference(newReference())
                .type(type)
                .status(status)
                .paymentId(payment.getId())
                .bookingId(payment.getBookingId())
                .bookingReference(payment.getBookingReference())
                .userId(payment.getUserId())
                .vendorId(payment.getVendorId())
                .studyHallId(payment.getStudyHallId())
                .paymentMethod(payment.getPaymentMethod())
                .amount(payment.getFinalAmount())
                .currency(payment.getCurrency())
                .occurredAt(occurredAt);
    }

    private static PaymentTransaction.PaymentTransactionBuilder withGateway(
            PaymentTransaction.PaymentTransactionBuilder builder, PaymentAttempt attempt) {
        if (attempt == null) {
            return builder;
        }
        return builder.gatewayProvider(attempt.getGatewayProvider())
                .gatewayOrderId(attempt.getGatewayOrderId())
                .gatewayPaymentId(attempt.getGatewayPaymentId());
    }

    static String newReference() {
        StringBuilder reference = new StringBuilder("TXN-");
        for (int i = 0; i < 12; i++) {
            reference.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        return reference.toString();
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }
}
