package com.spacz.studyhall.payment;

import com.spacz.studyhall.payment.service.impl.PaymentServiceImpl;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Refunds are temporarily disabled (spacz.payment.refund.enabled defaults to false): the refund job finds nothing
 * and processRefund returns before touching the repository or the gateway (both are null here, so any access
 * would fail).
 */
class RefundsDisabledTest {

    @Test
    void noRefundIsStartedWhileRefundsAreDisabled() {
        PaymentServiceImpl service = Mockito.mock(PaymentServiceImpl.class,
                Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));

        assertThat(service.findRefundPendingIds()).isEmpty();
        assertThatCode(() -> service.processRefund(42L)).doesNotThrowAnyException();
    }
}
