package com.spacz.studyhall.payment;

import com.spacz.studyhall.payment.gateway.PaymentGateway;
import com.spacz.studyhall.refund.RefundRepository;
import com.spacz.studyhall.refund.RefundService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;

/** spacz.payment.refund.enabled defaults to false: nothing is even looked up, and no money can leave. */
class RefundsDisabledTest {

    @Test
    void noRefundIsExecutedWhileRefundsAreSwitchedOff() {
        PaymentGateway gateway = Mockito.mock(PaymentGateway.class);
        RefundRepository refunds = Mockito.mock(RefundRepository.class);
        RefundService service = new RefundService(refunds, null, null, null, null, null, gateway, null, null, null, null,
                Mockito.mock(PlatformTransactionManager.class));

        assertThat(service.isGatewayEnabled()).isFalse();
        assertThat(service.findDueIds()).isEmpty();
        service.process(42L);
        Mockito.verifyNoInteractions(gateway, refunds);
    }
}
