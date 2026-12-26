package com.spacz.studyhall.payment.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.studyhall.payment.exception.PaymentException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RazorpayGatewayTest {

    private static final String BASE = "https://api.razorpay.test/v1";
    private static final GatewayCredentials CREDS = new GatewayCredentials("rzp_test_key", "key_secret", "hook_secret");

    private MockRestServiceServer server;
    private RazorpayGateway gateway;
    private PaymentGatewayConfigClient configClient;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        configClient = mock(PaymentGatewayConfigClient.class);
        when(configClient.getCredentials()).thenReturn(CREDS);
        gateway = new RazorpayGateway(restTemplate, new ObjectMapper(), configClient, BASE);
    }

    @Test
    void checkoutSignatureIsHmacSha256OfOrderPipePayment() throws Exception {
        String expected = hmac("order_1|pay_1", "key_secret");
        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_1", expected)).isTrue();
        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_2", expected)).isFalse();
        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_1", "")).isFalse();
        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_1", hmac("order_1|pay_1", "other"))).isFalse();
    }

    @Test
    void webhookSignatureCoversTheExactRawBody() throws Exception {
        String raw = "{\"id\":\"evt_1\",\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":"
                + "{\"id\":\"pay_9\",\"order_id\":\"order_9\",\"status\":\"captured\",\"amount\":49950,\"currency\":\"INR\"}}}}";
        WebhookVerificationResult ok = gateway.verifyAndParseWebhook(raw, hmac(raw, "hook_secret"));
        assertThat(ok.isSignatureValid()).isTrue();
        assertThat(ok.getGatewayEventId()).isEqualTo("evt_1");
        assertThat(ok.getStatus().getState()).isEqualTo(GatewayPaymentState.SUCCESS);
        assertThat(ok.getStatus().getGatewayOrderId()).isEqualTo("order_9");
        assertThat(ok.getStatus().getAmount()).isEqualByComparingTo("499.50");

        // One changed byte (e.g. re-serialized JSON) invalidates it.
        assertThat(gateway.verifyAndParseWebhook(raw + " ", hmac(raw, "hook_secret")).isSignatureValid()).isFalse();
        assertThat(gateway.verifyAndParseWebhook(raw, null).isSignatureValid()).isFalse();
    }

    @Test
    void paiseConversion() {
        assertThat(RazorpayGateway.toPaise(new BigDecimal("499.50"))).isEqualTo(49950L);
        assertThat(RazorpayGateway.toPaise(new BigDecimal("100"))).isEqualTo(10000L);
        assertThat(RazorpayGateway.toPaise(new BigDecimal("10.005"))).isEqualTo(1001L); // HALF_UP
        assertThat(RazorpayGateway.fromPaise(49950)).isEqualByComparingTo("499.50");
    }

    @Test
    void statusMapping() throws Exception {
        ObjectMapper om = new ObjectMapper();
        assertThat(state(om, "captured")).isEqualTo(GatewayPaymentState.SUCCESS);
        assertThat(state(om, "failed")).isEqualTo(GatewayPaymentState.FAILED);
        assertThat(state(om, "authorized")).isEqualTo(GatewayPaymentState.PENDING);
        assertThat(state(om, "created")).isEqualTo(GatewayPaymentState.PENDING);
        assertThat(state(om, "refunded")).isEqualTo(GatewayPaymentState.UNKNOWN);
    }

    @Test
    void createOrderSendsPaiseWithBasicAuthAndAutoCapture() {
        server.expect(requestTo(BASE + "/orders")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Basic " + java.util.Base64.getEncoder()
                        .encodeToString("rzp_test_key:key_secret".getBytes(StandardCharsets.UTF_8))))
                .andExpect(jsonPath("$.amount").value(49950))
                .andExpect(jsonPath("$.payment_capture").value(1))
                .andExpect(jsonPath("$.receipt").value("payment-1-attempt-1"))
                .andRespond(withSuccess("{\"id\":\"order_A\",\"status\":\"created\"}", MediaType.APPLICATION_JSON));
        GatewayOrder order = gateway.createOrder(CreateOrderCommand.builder().amount(new BigDecimal("499.50"))
                .currency("INR").receipt("payment-1-attempt-1").build());
        assertThat(order.getGatewayOrderId()).isEqualTo("order_A");
        server.verify();
    }

    @Test
    void fetchOrderStatusPrefersACapturedPaymentElseTheMostRecentOne() {
        server.expect(requestTo(BASE + "/orders/order_1/payments")).andRespond(withSuccess("""
                {"items":[{"id":"pay_new","status":"failed","created_at":200,"amount":100},
                          {"id":"pay_ok","status":"captured","created_at":100,"amount":100}]}""", MediaType.APPLICATION_JSON));
        assertThat(gateway.fetchOrderStatus("order_1").getGatewayPaymentId()).isEqualTo("pay_ok");

        server.reset();
        server.expect(requestTo(BASE + "/orders/order_2/payments")).andRespond(withSuccess("""
                {"items":[{"id":"pay_old","status":"failed","created_at":100},
                          {"id":"pay_new","status":"authorized","created_at":300}]}""", MediaType.APPLICATION_JSON));
        GatewayStatusResult latest = gateway.fetchOrderStatus("order_2");
        assertThat(latest.getGatewayPaymentId()).isEqualTo("pay_new");
        assertThat(latest.getState()).isEqualTo(GatewayPaymentState.PENDING);

        server.reset();
        server.expect(requestTo(BASE + "/orders/order_3/payments")).andRespond(withSuccess("{\"items\":[]}",
                MediaType.APPLICATION_JSON));
        assertThat(gateway.fetchOrderStatus("order_3").getState()).isEqualTo(GatewayPaymentState.PENDING);

        server.reset();
        server.expect(requestTo(BASE + "/orders/order_4/payments")).andRespond(withBadRequest());
        assertThat(gateway.fetchOrderStatus("order_4").getState()).isEqualTo(GatewayPaymentState.UNKNOWN);
    }

    @Test
    void findRefundRecognisesOurOwnRefundAndPrefersALiveOne() {
        server.expect(requestTo(BASE + "/payments/pay_1/refunds?count=100")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"items":[{"id":"rfnd_bad","status":"failed","amount":4000,"notes":{"refundReference":"RFD-A"}},
                                  {"id":"rfnd_ok","status":"processed","amount":4000,"notes":{"refundReference":"RFD-A"}},
                                  {"id":"rfnd_b","status":"processed","amount":6000,"notes":{"refundReference":"RFD-B"}}]}""",
                        MediaType.APPLICATION_JSON));
        GatewayRefund found = gateway.findRefund("pay_1", "RFD-A", null).orElseThrow();
        assertThat(found.getGatewayRefundId()).isEqualTo("rfnd_ok");
        assertThat(found.getState()).isEqualTo(GatewayRefund.State.PROCESSED);
        assertThat(found.getAmount()).isEqualByComparingTo("40.00");

        // Another seat's refund of the same payment is not ours; a refund of the whole amount is, whoever made it.
        server.reset();
        String others = "{\"items\":[{\"id\":\"rfnd_x\",\"status\":\"pending\",\"amount\":10000,\"notes\":[]}]}";
        server.expect(requestTo(BASE + "/payments/pay_1/refunds?count=100")).andRespond(withSuccess(others, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/payments/pay_1/refunds?count=100")).andRespond(withSuccess(others, MediaType.APPLICATION_JSON));
        assertThat(gateway.findRefund("pay_1", "RFD-C", null)).isEmpty();
        assertThat(gateway.findRefund("pay_1", "RFD-C", new BigDecimal("100.00")).orElseThrow().getState())
                .isEqualTo(GatewayRefund.State.PENDING);
    }

    @Test
    void createRefundSendsPartialAmountsInPaiseWithAnIdempotencyKey() {
        server.expect(requestTo(BASE + "/payments/pay_1/refund")).andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Refund-Idempotency", "RFD-A-1"))
                .andExpect(jsonPath("$.amount").value(4050))
                .andExpect(jsonPath("$.receipt").value("RFD-A-1"))
                .andExpect(jsonPath("$.notes.refundReference").value("RFD-A"))
                .andRespond(withSuccess("{\"id\":\"rfnd_1\",\"status\":\"pending\",\"amount\":4050}", MediaType.APPLICATION_JSON));
        GatewayRefund refund = gateway.createRefund("pay_1", new BigDecimal("40.50"), "RFD-A", "RFD-A-1");
        assertThat(refund.getState()).as("pending is not refunded").isEqualTo(GatewayRefund.State.PENDING);

        server.reset(); // the whole payment: no amount, the gateway returns everything it captured
        server.expect(requestTo(BASE + "/payments/pay_1/refund")).andExpect(jsonPath("$.amount").doesNotExist())
                .andRespond(withSuccess("{\"id\":\"rfnd_2\",\"status\":\"processed\",\"amount\":10000}", MediaType.APPLICATION_JSON));
        assertThat(gateway.createRefund("pay_1", null, "RFD-B", "RFD-B-1").getState()).isEqualTo(GatewayRefund.State.PROCESSED);
    }

    @Test
    void aRefusedRefundIsFailedButAnUnclearAnswerIsNot() {
        server.expect(requestTo(BASE + "/payments/pay_1/refund")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"code\":\"BAD_REQUEST_ERROR\",\"description\":\"Insufficient balance\"}}"));
        GatewayRefund refused = gateway.createRefund("pay_1", null, "RFD-A", "RFD-A-1");
        assertThat(refused.getState()).isEqualTo(GatewayRefund.State.FAILED);
        assertThat(refused.getFailureReason()).isEqualTo("Insufficient balance");

        for (var answer : java.util.Map.of(HttpStatus.BAD_GATEWAY, "x", HttpStatus.CONFLICT, "in progress",
                HttpStatus.UNAUTHORIZED, "x", HttpStatus.BAD_REQUEST, "Duplicate receipt found for this refund request.").entrySet()) {
            server.reset();
            server.expect(requestTo(BASE + "/payments/pay_1/refund")).andRespond(withStatus(answer.getKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":{\"description\":\"" + answer.getValue() + "\"}}"));
            assertThatThrownBy(() -> gateway.createRefund("pay_1", null, "RFD-A", "RFD-A-1"))
                    .as(answer.toString()).isInstanceOf(PaymentException.class);
        }
    }

    @Test
    void refundWebhooksAreAboutTheRefundNotThePayment() throws Exception {
        String raw = "{\"event\":\"refund.processed\",\"payload\":{\"refund\":{\"entity\":{\"id\":\"rfnd_1\",\"payment_id\":\"pay_1\","
                + "\"amount\":4050,\"status\":\"processed\",\"notes\":{\"refundReference\":\"RFD-A\"}}},"
                + "\"payment\":{\"entity\":{\"id\":\"pay_1\",\"order_id\":\"order_1\",\"status\":\"captured\",\"amount\":10000}}}}";
        WebhookVerificationResult result = gateway.verifyAndParseWebhook(raw, hmac(raw, "hook_secret"));
        assertThat(result.getRefund().getGatewayRefundId()).isEqualTo("rfnd_1");
        assertThat(result.getRefund().getGatewayPaymentId()).isEqualTo("pay_1");
        assertThat(result.getRefund().getRefundReference()).isEqualTo("RFD-A");
        assertThat(result.getRefund().getState()).isEqualTo(GatewayRefund.State.PROCESSED);
        assertThat(result.getGatewayEventId()).contains("rfnd_1", "refund.processed");
        assertThat(gateway.verifyAndParseWebhook(raw, "forged").isSignatureValid()).isFalse();
    }

    @Test
    void unconfiguredGatewayFailsFastAndCredentialsNeverPrint() {
        when(configClient.getCredentials()).thenReturn(null);
        assertThatThrownBy(() -> gateway.getPublicKeyId())
                .isInstanceOf(PaymentException.class)
                .hasMessageContaining("PUT /api/admin/payment-gateway/razorpay");
        assertThat(CREDS.toString()).doesNotContain("key_secret").doesNotContain("hook_secret");
    }

    private static GatewayPaymentState state(ObjectMapper om, String rzpStatus) throws Exception {
        return RazorpayGateway.toStatusResult(om.readTree("{\"status\":\"" + rzpStatus + "\"}"), "o").getState();
    }

    private static String hmac(String data, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }
}
