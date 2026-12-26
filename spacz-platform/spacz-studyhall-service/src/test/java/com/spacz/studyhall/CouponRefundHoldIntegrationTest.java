package com.spacz.studyhall;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.studyhall.client.AdminServiceClient;
import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.client.dto.OfferDto;
import com.spacz.studyhall.payment.enums.PaymentMode;
import com.spacz.studyhall.payment.gateway.CreateOrderCommand;
import com.spacz.studyhall.payment.gateway.GatewayOrder;
import com.spacz.studyhall.payment.gateway.GatewayPaymentState;
import com.spacz.studyhall.payment.gateway.GatewayRefund;
import com.spacz.studyhall.payment.gateway.GatewayStatusResult;
import com.spacz.studyhall.payment.gateway.PaymentGateway;
import com.spacz.studyhall.payment.gateway.PaymentModeConfigClient;
import com.spacz.studyhall.payment.gateway.WebhookVerificationResult;
import com.spacz.studyhall.payment.exception.PaymentException;
import com.spacz.studyhall.payment.enums.PaymentErrorCode;
import com.spacz.studyhall.payment.service.PaymentService;
import com.spacz.studyhall.refund.RefundService;
import com.spacz.studyhall.service.BookingService;
import com.spacz.studyhall.support.ApiTestSupport;
import com.spacz.studyhall.support.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Seat holds per payment method, coupons and refunds through the HTTP API (H2, Razorpay mocked at the PaymentGateway
 * seam). What needs real row locks and partial indexes is in CouponRefundRacePostgresTest.
 */
@SpringBootTest(properties = "spacz.payment.refund.enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CouponRefundHoldIntegrationTest extends ApiTestSupport {

    private static final AtomicLong IDS = new AtomicLong(188_000);
    private static final long ADMIN = 1L;

    @MockitoBean
    private UserServiceClient userServiceClient;
    @MockitoBean
    private AdminServiceClient adminServiceClient;
    @MockitoBean
    private PaymentGateway gateway;
    @MockitoBean
    private PaymentModeConfigClient modeClient;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private BookingService bookingService;
    @Autowired
    private RefundService refundService;
    @Autowired
    private JdbcTemplate jdbc;

    private long vendorId;
    private long hallId;
    private long seatId;
    private long secondSeatId;

    @BeforeEach
    void setUp() throws Exception {
        when(modeClient.getCurrentMode()).thenReturn(PaymentMode.BOTH);
        when(gateway.getProviderName()).thenReturn("RAZORPAY");
        when(gateway.getPublicKeyId()).thenReturn("rzp_test_public");
        when(gateway.createOrder(any(CreateOrderCommand.class))).thenAnswer(inv -> GatewayOrder.builder()
                .gatewayOrderId("order_" + shortId()).amountPaise(0).currency("INR").status("created").build());
        when(gateway.verifyCheckoutSignature(anyString(), anyString(), eq("good-signature"))).thenReturn(true);
        when(gateway.findRefund(anyString(), anyString(), any())).thenReturn(Optional.empty());

        vendorId = IDS.incrementAndGet();
        long[] ids = liveHall(vendorId);
        hallId = ids[0];
        seatId = ids[1];
        secondSeatId = ids[2];
    }

    // ── Seat holds ──────────────────────────────────────────────────────────

    @Test
    void payAtHallHoldsTheSeatForFifteenMinutesThenReleasesIt() throws Exception {
        long student = user();
        long bookingId = book(student, seatId, 3, null).path("id").asLong();
        jdbc.update("update bookings set hold_expires_at = now() + interval '1' minute where id = ?", bookingId); // 9 min in checkout
        long paymentId = pay(student, bookingId, "PAY_AT_HALL").path("paymentId").asLong();

        assertThat(jdbc.queryForObject("select hold_type from bookings where id = ?", String.class, bookingId)).isEqualTo("PAY_AT_HALL");
        assertThat(isTrue("select hold_expires_at between now() + interval '14' minute and now() + interval '15' minute "
                + "from bookings where id = ?", bookingId)).as("15 minutes from choosing Pay at Hall").isTrue();
        assertThat(isTrue("select p.expires_at = b.hold_expires_at from payments p join bookings b on b.id = p.booking_id where p.id = ?",
                paymentId)).isTrue();

        // Cancelling and choosing it again does not start the 15 minutes over.
        jdbc.update("update payments set created_at = now() - interval '10' minute where id = ?", paymentId);
        send(post("/api/payments/{id}/cancel", paymentId), bearer(student), null).andExpect(status().isOk());
        long again = pay(student, bookingId, "PAY_AT_HALL").path("paymentId").asLong();
        assertThat(isTrue("select hold_expires_at <= now() + interval '5' minute from bookings where id = ?", bookingId)).isTrue();

        // Time over: seat, booking and payment change together; somebody else can book the seat at once.
        jdbc.update("update payments set expires_at = now() - interval '1' second where id = ?", again);
        paymentService.expirePayAtHallSession(again);
        assertThat(paymentStatus(again)).isEqualTo("EXPIRED");
        assertThat(bookingStatus(bookingId)).isEqualTo("EXPIRED");
        book(user(), seatId, 3, null);
    }

    @Test
    void theClockReleasesPayAtHallSeatsButNeverASeatWithAnOpenOnlinePayment() throws Exception {
        long hallPayer = user();
        long hallBooking = book(hallPayer, seatId, 4, null).path("id").asLong();
        pay(hallPayer, hallBooking, "PAY_AT_HALL");
        long onlinePayer = user();
        long onlineBooking = book(onlinePayer, secondSeatId, 4, null).path("id").asLong();
        JsonNode online = pay(onlinePayer, onlineBooking, "ONLINE");
        jdbc.update("update bookings set hold_expires_at = now() - interval '20' minute where id in (?, ?)", hallBooking, onlineBooking);
        jdbc.update("update payments set expires_at = now() - interval '20' minute where booking_id in (?, ?)", hallBooking, onlineBooking);

        bookingService.expireHolds(500);
        assertThat(bookingStatus(hallBooking)).isEqualTo("EXPIRED");
        assertThat(bookingStatus(onlineBooking)).isEqualTo("PENDING");
        // Another student can't take it either, while the gateway has not been asked.
        bookAttempt(user(), secondSeatId, 4, null).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("SEAT_UNAVAILABLE"));

        // The student paid by a slow method: the gateway says "not finished", so the seat stays theirs...
        String order = online.path("gatewayOrderId").asText();
        long paymentId = online.path("paymentId").asLong();
        when(gateway.fetchOrderStatus(order)).thenReturn(gatewayStatus(GatewayPaymentState.PENDING, order, "pay_slow", null));
        paymentService.reconcileOnePayment(paymentId);
        assertThat(paymentStatus(paymentId)).isEqualTo("PROCESSING");
        assertThat(bookingStatus(onlineBooking)).isEqualTo("PENDING");
        // ...and a late capture confirms it.
        when(gateway.fetchOrderStatus(order)).thenReturn(gatewayStatus(GatewayPaymentState.SUCCESS, order, "pay_slow", online.path("amount").asText()));
        paymentService.reconcileOnePayment(paymentId);
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCESS");
        assertThat(bookingStatus(onlineBooking)).isEqualTo("CONFIRMED");
    }

    @Test
    void anUnfinishedOnlinePaymentReleasesTheSeatOnceTheGatewaySaysSoOrTheWaitIsOver() throws Exception {
        // Nothing was ever paid.
        long student = user();
        long quiet = book(student, seatId, 5, null).path("id").asLong();
        JsonNode p1 = pay(student, quiet, "ONLINE");
        // Paid, but never finished: longer than spacz.payment.max-pending-wait.
        long student2 = user();
        long stuck = book(student2, secondSeatId, 5, null).path("id").asLong();
        JsonNode p2 = pay(student2, stuck, "ONLINE");
        jdbc.update("update bookings set hold_expires_at = now() - interval '1' minute where id in (?, ?)", quiet, stuck);
        jdbc.update("update payments set expires_at = now() - interval '1' minute where id = ?", p1.path("paymentId").asLong());
        jdbc.update("update payments set expires_at = now() - interval '31' minute where id = ?", p2.path("paymentId").asLong());
        when(gateway.fetchOrderStatus(p1.path("gatewayOrderId").asText()))
                .thenReturn(gatewayStatus(GatewayPaymentState.PENDING, p1.path("gatewayOrderId").asText(), null, null));
        when(gateway.fetchOrderStatus(p2.path("gatewayOrderId").asText()))
                .thenReturn(gatewayStatus(GatewayPaymentState.PENDING, p2.path("gatewayOrderId").asText(), "pay_stuck", null));

        for (JsonNode p : List.of(p1, p2)) {
            paymentService.reconcileOnePayment(p.path("paymentId").asLong());
            assertThat(paymentStatus(p.path("paymentId").asLong())).isEqualTo("EXPIRED");
        }
        assertThat(bookingStatus(quiet)).isEqualTo("EXPIRED");
        assertThat(bookingStatus(stuck)).isEqualTo("EXPIRED");
        book(user(), seatId, 5, null);
    }

    @Test
    void cancelledOrFailedOnlinePaymentKeepsTheRestOfTheCheckoutHoldForARetry() throws Exception {
        long student = user();
        long bookingId = book(student, seatId, 6, null).path("id").asLong();
        JsonNode payment = pay(student, bookingId, "ONLINE");
        String order = payment.path("gatewayOrderId").asText();
        when(gateway.fetchOrderStatus(order)).thenReturn(gatewayStatus(GatewayPaymentState.PENDING, order, null, null));
        send(post("/api/payments/{id}/cancel", payment.path("paymentId").asLong()), bearer(student), null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(bookingStatus(bookingId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select hold_type from bookings where id = ?", String.class, bookingId)).isEqualTo("CHECKOUT");
        send(post("/api/payments/{id}/retry", payment.path("paymentId").asLong()), bearer(student), null)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.attemptNumber").value(2));
        assertThat(jdbc.queryForObject("select hold_type from bookings where id = ?", String.class, bookingId)).isEqualTo("ONLINE_PAYMENT");

        // Failed after the hold time was over: released once the gateway confirms it, nothing recorded as paid.
        String order2 = jdbc.queryForObject("select gateway_order_id from payment_attempts where payment_id = ? and attempt_number = 2",
                String.class, payment.path("paymentId").asLong());
        jdbc.update("update bookings set hold_expires_at = now() - interval '1' minute where id = ?", bookingId);
        webhook("evt_f_" + shortId(), gatewayStatus(GatewayPaymentState.FAILED, order2, "pay_f", null));
        assertThat(paymentStatus(payment.path("paymentId").asLong())).isEqualTo("FAILED");
        assertThat(bookingStatus(bookingId)).as("not asked yet").isEqualTo("PENDING");
        when(gateway.fetchOrderStatus(order2)).thenReturn(gatewayStatus(GatewayPaymentState.FAILED, order2, "pay_f", null));
        settleHolds();
        assertThat(bookingStatus(bookingId)).isEqualTo("EXPIRED");
        assertThat(count("select count(*) from payment_transactions where booking_id = ?", bookingId)).isZero();
    }

    // ── Coupons ─────────────────────────────────────────────────────────────

    /** The student closes Razorpay after a declined card, but a UPI payment from the same window is still running. */
    @Test
    void aLapsedHoldIsReleasedOnlyAfterTheGatewayConfirmsNothingIsOnItsWay() throws Exception {
        long student = user();
        long bookingId = book(student, seatId, 40, null).path("id").asLong();
        JsonNode payment = pay(student, bookingId, "ONLINE");
        String orderId = payment.path("gatewayOrderId").asText();
        long paymentId = payment.path("paymentId").asLong();
        webhook("evt_declined_" + bookingId, atGateway(orderId, GatewayPaymentState.FAILED, "pay_card"));
        when(gateway.fetchOrderStatus(orderId)).thenReturn(atGateway(orderId, GatewayPaymentState.PENDING, "pay_upi"));

        // No second charge over the one in progress.
        send(post("/api/payments/{id}/retry", paymentId), bearer(student), null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("PAYMENT_ALREADY_PROCESSING"));

        // The hold runs out: neither the clock nor another student gets the seat while the bank is working on it.
        lapse(bookingId);
        bookingService.expireHolds(500);
        settleHolds();
        assertThat(bookingStatus(bookingId)).isEqualTo("PENDING");
        send(get("/api/bookings/{id}", bookingId), bearer(student), null)
                .andExpect(jsonPath("$.releaseCheckPending").value(true));
        bookRefused(user(), seatId, 40);

        // The money arrives (no webhook): the next check confirms the booking.
        when(gateway.fetchOrderStatus(orderId)).thenReturn(captured(orderId, "pay_upi", payment.path("amount").asText()));
        settleHolds();
        assertThat(bookingStatus(bookingId)).isEqualTo("CONFIRMED");
        send(get("/api/payments/{id}", paymentId), bearer(student), null).andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    void aCancelledPaymentKeepsTheSeatForTheHoldTimeThenTheGatewayIsAskedBeforeRelease() throws Exception {
        long student = user();
        long bookingId = book(student, seatId, 41, null).path("id").asLong();
        JsonNode payment = pay(student, bookingId, "ONLINE");
        String orderId = payment.path("gatewayOrderId").asText();
        when(gateway.fetchOrderStatus(orderId)).thenReturn(atGateway(orderId, GatewayPaymentState.PENDING, null));
        send(post("/api/payments/{id}/cancel", payment.path("paymentId").asLong()), bearer(student), null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        settleHolds();
        assertThat(bookingStatus(bookingId)).as("hold time not over").isEqualTo("PENDING");
        bookRefused(user(), seatId, 41);

        lapse(bookingId);
        bookingService.expireHolds(500);
        assertThat(bookingStatus(bookingId)).as("the clock alone does not release it").isEqualTo("PENDING");
        settleHolds();
        assertThat(bookingStatus(bookingId)).isEqualTo("EXPIRED");
        book(user(), seatId, 41, null);
    }

    @Test
    void anUnreachableGatewayKeepsTheSeatOnlyForTheLongestWait() throws Exception {
        long student = user();
        long bookingId = book(student, seatId, 42, null).path("id").asLong();
        JsonNode payment = pay(student, bookingId, "ONLINE");
        when(gateway.fetchOrderStatus(anyString())).thenThrow(new IllegalStateException("gateway down"));
        send(post("/api/payments/{id}/cancel", payment.path("paymentId").asLong()), bearer(student), null).andExpect(status().isOk());
        lapse(bookingId);
        settleHolds();
        assertThat(bookingStatus(bookingId)).isEqualTo("PENDING");
        jdbc.update("update bookings set hold_expires_at = now() - interval '31' minute where id = ?", bookingId);
        settleHolds();
        assertThat(bookingStatus(bookingId)).isEqualTo("EXPIRED");
    }

    @Test
    void retryingAPaymentThatHadGoneThroughConfirmsItInsteadOfChargingAgain() throws Exception {
        long student = user();
        long bookingId = book(student, seatId, 43, null).path("id").asLong();
        JsonNode payment = pay(student, bookingId, "ONLINE");
        String orderId = payment.path("gatewayOrderId").asText();
        webhook("evt_first_failed_" + bookingId, atGateway(orderId, GatewayPaymentState.FAILED, "pay_1"));
        when(gateway.fetchOrderStatus(orderId)).thenReturn(captured(orderId, "pay_2", payment.path("amount").asText()));
        send(post("/api/payments/{id}/retry", payment.path("paymentId").asLong()), bearer(student), null)
                .andExpect(jsonPath("$.status").value("SUCCESS")).andExpect(jsonPath("$.attemptNumber").value(1));
        assertThat(bookingStatus(bookingId)).isEqualTo("CONFIRMED");
        verify(gateway, times(1)).createOrder(any());
    }

    @Test
    void everySeatOfAGroupStaysHeldAfterACancelledPaymentAndIsReleasedTogether() throws Exception {
        long student = user();
        String body = """
                {"studyHallId":%d,"seatIds":[%d,%d],"startDate":"%s","endDate":"%s"}"""
                .formatted(hallId, seatId, secondSeatId, day(44), day(44));
        JsonNode primary = json(send(post("/api/bookings/group"), bearer(student), body).andExpect(status().isCreated()));
        long bookingId = primary.path("id").asLong();
        String group = primary.path("groupReference").asText();
        JsonNode payment = pay(student, bookingId, "ONLINE");
        String orderId = payment.path("gatewayOrderId").asText();
        when(gateway.fetchOrderStatus(orderId)).thenReturn(atGateway(orderId, GatewayPaymentState.PENDING, null));
        send(post("/api/payments/{id}/cancel", payment.path("paymentId").asLong()), bearer(student), null).andExpect(status().isOk());
        String inState = "select count(*) from bookings where group_reference = ? and status = ?";
        assertThat(jdbc.queryForObject(inState, Integer.class, group, "PENDING")).isEqualTo(2);
        jdbc.update("update bookings set hold_expires_at = now() - interval '1' minute where group_reference = ?", group);
        settleHolds();
        assertThat(jdbc.queryForObject(inState, Integer.class, group, "EXPIRED")).isEqualTo(2);
    }

    private void lapse(long bookingId) {
        jdbc.update("update bookings set hold_expires_at = now() - interval '1' minute where id = ?", bookingId);
    }

    private void settleHolds() {
        paymentService.findHoldsAwaitingPaymentCheck().forEach(paymentService::settleLapsedHold);
    }

    private void bookRefused(long student, long seat, int ahead) throws Exception {
        bookAttempt(student, seat, ahead, null).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("SEAT_UNAVAILABLE"));
    }

    private static GatewayStatusResult captured(String orderId, String paymentId, String amount) {
        return gatewayStatus(GatewayPaymentState.SUCCESS, orderId, paymentId, amount);
    }

    private static GatewayStatusResult atGateway(String orderId, GatewayPaymentState state, String paymentId) {
        return GatewayStatusResult.builder().state(state).gatewayOrderId(orderId).gatewayPaymentId(paymentId).build();
    }

    @Test
    void couponIsPricedOnTheServerAndUsedOnlyWhenTheBookingIsConfirmed() throws Exception {
        String code = coupon("PERCENTAGE", "50", "\"maxDiscount\":40,\"perUserLimit\":1,\"totalUsageLimit\":5");
        long student = user();
        // 2 days x 120 = 240; 50% = 120, capped at 40. Any case works; the client's idea of a price is never read.
        send(post("/api/bookings/quote"), bearer(student), body(seatId, 7, 2, code.toLowerCase()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.baseAmount").value(240.0))
                .andExpect(jsonPath("$.couponCode").value(code)).andExpect(jsonPath("$.couponDiscount").value(40.0))
                .andExpect(jsonPath("$.discountAmount").value(40.0)).andExpect(jsonPath("$.totalPrice").value(200.0));
        assertThat(uses(code, "RESERVED")).as("a quote reserves nothing").isZero();

        JsonNode booking = json(send(post("/api/bookings"), bearer(student), body(seatId, 7, 2, code)
                .replace("{", "{\"totalPrice\":1,\"couponDiscount\":239,")).andExpect(status().isCreated()));
        long bookingId = booking.path("id").asLong();
        assertThat(booking.path("totalPrice").decimalValue()).isEqualByComparingTo("200");
        assertThat(uses(code, "RESERVED")).isEqualTo(1);

        // Opening, cancelling and retrying payments never uses it up.
        JsonNode payment = pay(student, bookingId, "ONLINE");
        assertThat(payment.path("amount").decimalValue()).isEqualByComparingTo("200");
        String order = payment.path("gatewayOrderId").asText();
        when(gateway.fetchOrderStatus(order)).thenReturn(gatewayStatus(GatewayPaymentState.PENDING, order, null, null));
        send(post("/api/payments/{id}/cancel", payment.path("paymentId").asLong()), bearer(student), null).andExpect(status().isOk());
        assertThat(uses(code, "REDEEMED")).isZero();
        JsonNode retry = json(send(post("/api/payments/{id}/retry", payment.path("paymentId").asLong()), bearer(student), null));

        String event = "evt_c_" + shortId();
        GatewayStatusResult captured = gatewayStatus(GatewayPaymentState.SUCCESS, retry.path("gatewayOrderId").asText(), "pay_c" + shortId(), "200");
        webhook(event, captured);
        webhook(event, captured); // delivered twice
        webhook(event + "b", captured); // and once more as another event
        assertThat(bookingStatus(bookingId)).isEqualTo("CONFIRMED");
        assertThat(uses(code, "REDEEMED")).isEqualTo(1);
        assertThat(count("select count(*) from payment_transactions where booking_id = ? and type = 'PAYMENT'", bookingId)).isEqualTo(1);

        bookAttempt(student, secondSeatId, 20, code).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("COUPON_ALREADY_USED"));

        // Seen by the hall's partner (its own halls only) and by admins.
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        mvc.perform(get("/api/vendors/me/coupons/redemptions").header("Authorization", vendor))
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.content[0].discountAmount").value(40.0))
                .andExpect(jsonPath("$.content[0].bookingReference").value(booking.path("bookingReference").asText()))
                .andExpect(jsonPath("$.content[0].studentPhone").isEmpty());
        long otherVendor = IDS.incrementAndGet();
        liveHall(otherVendor);
        mvc.perform(get("/api/vendors/me/coupons/redemptions").header("Authorization", TestTokens.bearer(otherVendor, "VENDOR")))
                .andExpect(jsonPath("$.totalElements").value(0));
        internal(get("/internal/coupons").param("q", code), null).andExpect(jsonPath("$.content[0].redeemedCount").value(1))
                .andExpect(jsonPath("$.content[0].remainingUses").value(4)).andExpect(jsonPath("$.content[0].totalDiscount").value(40.0));
        internal(get("/internal/coupons/redemptions").param("couponId", couponId(code) + ""), null)
                .andExpect(jsonPath("$.content[0].userId").value(student));
    }

    @Test
    void everyReasonACouponCannotBeUsedHasItsOwnAnswer() throws Exception {
        long student = user();
        refused(student, "NOSUCHCODE", "COUPON_INVALID");
        String expired = coupon("FIXED", "10", "");
        jdbc.update("update coupons set starts_at = now() - interval '2' day, expires_at = now() - interval '1' second where code = ?", expired);
        refused(student, expired, "COUPON_EXPIRED");
        String inactive = coupon("FIXED", "10", "\"active\":false");
        refused(student, inactive, "COUPON_INACTIVE");
        String future = coupon("FIXED", "10", "");
        jdbc.update("update coupons set starts_at = now() + interval '1' day where code = ?", future);
        refused(student, future, "COUPON_NOT_STARTED");
        refused(student, coupon("FIXED", "10", "\"minBookingAmount\":1000"), "COUPON_MIN_AMOUNT");
        refused(student, coupon("FIXED", "10", "\"applicablePlan\":\"MONTHLY\""), "COUPON_PLAN_NOT_ELIGIBLE");
        long[] elsewhere = liveHall(IDS.incrementAndGet());
        String otherHall = coupon("FIXED", "10", "\"studyHallIds\":[" + elsewhere[0] + "]");
        refused(student, otherHall, "COUPON_HALL_NOT_ELIGIBLE");
        String archived = coupon("FIXED", "10", "");
        internal(delete("/internal/coupons/{id}", couponId(archived)), null).andExpect(status().isOk());
        refused(student, archived, "COUPON_INVALID");

        String once = coupon("FIXED", "10", "\"totalUsageLimit\":1");
        long first = book(user(), secondSeatId, 8, once).path("id").asLong();
        refused(student, once, "COUPON_USAGE_LIMIT_REACHED");
        // The first student never pays: the use comes back.
        jdbc.update("update bookings set hold_expires_at = now() - interval '1' minute where id = ?", first);
        bookingService.expireHolds(500);
        assertThat(uses(once, "RELEASED")).isEqualTo(1);
        book(student, seatId, 8, once);
    }

    @Test
    void fixedCouponsNeverMakeABookingFreeAndGroupsShareOneUse() throws Exception {
        String big = coupon("FIXED", "5000", "");
        assertThat(book(user(), seatId, 9, big).path("totalPrice").decimalValue()).isEqualByComparingTo("1.00");

        String code = coupon("FIXED", "25.01", "");
        long student = user();
        LocalDate day = day(10);
        JsonNode group = json(send(post("/api/bookings/group"), bearer(student), "{\"studyHallId\":" + hallId + ",\"seatIds\":["
                + seatId + "," + secondSeatId + "],\"startDate\":\"" + day + "\",\"endDate\":\"" + day + "\",\"couponCode\":\"" + code + "\"}")
                .andExpect(status().isCreated())).path("group");
        assertThat(group.path("totalPrice").decimalValue()).isEqualByComparingTo("214.99");
        assertThat(group.path("couponDiscount").decimalValue()).isEqualByComparingTo("25.01");
        assertThat(uses(code, "RESERVED")).isEqualTo(1);
        JsonNode payment = pay(student, group.path("primaryBookingId").asLong(), "ONLINE");
        assertThat(payment.path("amount").decimalValue()).isEqualByComparingTo("214.99");
        webhook("evt_g_" + shortId(), gatewayStatus(GatewayPaymentState.SUCCESS, payment.path("gatewayOrderId").asText(), "pay_g" + shortId(), "214.99"));
        assertThat(uses(code, "REDEEMED")).isEqualTo(1);
    }

    @Test
    void aCouponCanBeChangedWhileUnpaidAndAPaymentAtTheOldPriceIsReturned() throws Exception {
        String code = coupon("FIXED", "20", "");
        long student = user();
        long bookingId = book(student, seatId, 11, null).path("id").asLong();
        JsonNode payment = pay(student, bookingId, "ONLINE"); // 120
        send(put("/api/bookings/{id}/coupon", bookingId), bearer(student), "{\"code\":\"" + code + "\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("PAYMENT_ALREADY_PROCESSING"));
        String order = payment.path("gatewayOrderId").asText();
        when(gateway.fetchOrderStatus(order)).thenReturn(gatewayStatus(GatewayPaymentState.PENDING, order, null, null));
        send(post("/api/payments/{id}/cancel", payment.path("paymentId").asLong()), bearer(student), null).andExpect(status().isOk());

        send(put("/api/bookings/{id}/coupon", bookingId), bearer(user()), "{\"code\":\"" + code + "\"}").andExpect(status().isNotFound());
        send(put("/api/bookings/{id}/coupon", bookingId), bearer(student), "{\"code\":\"" + code + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalPrice").value(100.0));
        send(delete("/api/bookings/{id}/coupon", bookingId), bearer(student), null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalPrice").value(120.0)).andExpect(jsonPath("$.couponCode").isEmpty());
        send(put("/api/bookings/{id}/coupon", bookingId), bearer(student), "{\"code\":\"" + code + "\"}").andExpect(status().isOk());
        send(post("/api/payments/{id}/retry", payment.path("paymentId").asLong()), bearer(student), null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("PAYMENT_RETRY_NOT_ALLOWED"));

        // The first checkout (120) is captured after all: not a paid 100-rupee booking, but money to give back.
        webhook("evt_old_" + shortId(), gatewayStatus(GatewayPaymentState.SUCCESS, order, "pay_old" + shortId(), "120"));
        assertThat(paymentStatus(payment.path("paymentId").asLong())).isEqualTo("REFUND_PENDING");
        assertThat(bookingStatus(bookingId)).isEqualTo("PENDING");
        assertThat(uses(code, "RESERVED")).isEqualTo(1);
    }

    @Test
    void aLateCaptureMayNotExceedACouponLimitThatWasUsedUpMeanwhile() throws Exception {
        String code = coupon("FIXED", "20", "\"totalUsageLimit\":1");
        long late = user();
        long lateBooking = book(late, seatId, 12, code).path("id").asLong();
        JsonNode payment = pay(late, lateBooking, "ONLINE");
        String order = payment.path("gatewayOrderId").asText();
        when(gateway.fetchOrderStatus(order)).thenReturn(gatewayStatus(GatewayPaymentState.PENDING, order, null, null));
        jdbc.update("update bookings set hold_expires_at = now() - interval '1' minute where id = ?", lateBooking);
        jdbc.update("update payments set expires_at = now() - interval '1' minute where id = ?", payment.path("paymentId").asLong());
        paymentService.reconcileOnePayment(payment.path("paymentId").asLong());
        book(user(), secondSeatId, 12, code); // takes the only use

        webhook("evt_lim_" + shortId(), gatewayStatus(GatewayPaymentState.SUCCESS, order, "pay_lim" + shortId(), "100"));
        assertThat(paymentStatus(payment.path("paymentId").asLong())).isEqualTo("REFUND_PENDING");
        assertThat(count("select count(*) from coupon_redemptions where coupon_code = ? and status in ('RESERVED','REDEEMED')", code)).isEqualTo(1);
    }

    @Test
    void couponManagementRulesAndAccess() throws Exception {
        String code = coupon("PERCENTAGE", "10", "");
        long id = couponId(code);
        internal(post("/internal/coupons"), couponBody(code, "FIXED", "10", "")).andExpect(status().isConflict());
        internal(post("/internal/coupons"), couponBody("OVER100", "PERCENTAGE", "101", "")).andExpect(status().isBadRequest());
        internal(post("/internal/coupons"), couponBody("a b", "FIXED", "1", "")).andExpect(status().isBadRequest());
        book(user(), seatId, 13, code);
        internal(put("/internal/coupons/{id}", id), couponBody("RENAMED1", "PERCENTAGE", "10", ""))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("COUPON_CODE_LOCKED"));
        internal(put("/internal/coupons/{id}", id), couponBody(code, "PERCENTAGE", "15", ""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.discountValue").value(15.0));
        internal(patch("/internal/coupons/{id}/active", id), "{\"active\":false}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("INACTIVE"));
        internal(get("/internal/coupons").param("q", code).param("state", "ACTIVE"), null).andExpect(jsonPath("$.totalElements").value(0));
        internal(get("/internal/coupons").param("q", code).param("state", "INACTIVE"), null).andExpect(jsonPath("$.totalElements").value(1));
        internal(get("/internal/coupons").param("q", code).param("state", "EXHAUSTED"), null).andExpect(jsonPath("$.totalElements").value(0));

        // Nobody but admin-service reaches the management endpoints.
        mvc.perform(get("/internal/coupons").header("Authorization", TestTokens.bearer(vendorId, "VENDOR"))).andExpect(status().is4xxClientError());
        send(get("/api/vendors/me/coupons"), bearer(user()), null).andExpect(status().isForbidden());

        // A hall-only coupon is visible to that hall's partner, not to others; same for students' lists.
        String mine = coupon("FIXED", "10", "\"studyHallIds\":[" + hallId + "]");
        long stranger = IDS.incrementAndGet();
        long[] strangerHall = liveHall(stranger);
        mvc.perform(get("/api/vendors/me/coupons/{id}", couponId(mine)).header("Authorization", TestTokens.bearer(vendorId, "VENDOR")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.halls.length()").value(1));
        mvc.perform(get("/api/vendors/me/coupons/{id}", couponId(mine)).header("Authorization", TestTokens.bearer(stranger, "VENDOR")))
                .andExpect(status().isNotFound());
        assertThat(json(send(get("/api/coupons/available").param("studyHallId", hallId + "").param("plan", "DAILY").param("amount", "120"),
                bearer(user()), null)).toString()).contains(mine);
        assertThat(json(send(get("/api/coupons/available").param("studyHallId", strangerHall[0] + ""), bearer(user()), null)).toString())
                .doesNotContain(mine);
    }

    // ── Refunds ─────────────────────────────────────────────────────────────

    @Test
    void requestApprovalAndGatewayAreSeparateStepsAndCancellingRefundsNothing() throws Exception {
        long student = user();
        String gatewayPayment = "pay_r" + shortId();
        long bookingId = paidBooking(student, seatId, 14, gatewayPayment);
        long paymentId = jdbc.queryForObject("select id from payments where booking_id = ?", Long.class, bookingId);
        eligibility(student, bookingId).andExpect(jsonPath("$.eligible").value(false)).andExpect(jsonPath("$.code").value("BOOKING_NOT_CANCELLED"));
        requestRefund(student, bookingId).andExpect(status().isUnprocessableEntity());

        cancelBooking(student, bookingId);
        assertThat(count("select count(*) from payment_refunds where booking_id = ?", bookingId)).isZero();
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCESS");
        eligibility(student, bookingId).andExpect(jsonPath("$.eligible").value(true)).andExpect(jsonPath("$.maxAmount").value(120.0));
        eligibility(user(), bookingId).andExpect(status().isNotFound());
        requestRefund(user(), bookingId).andExpect(status().isNotFound());

        long refundId = json(requestRefund(student, bookingId).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REQUESTED")).andExpect(jsonPath("$.amount").isEmpty())).path("id").asLong();
        requestRefund(student, bookingId).andExpect(status().isConflict());
        assertThat(refundService.findDueIds()).doesNotContain(refundId);

        // Only an admin decides, and never about more than was paid.
        send(post("/internal/refunds/{id}/approve", refundId), bearer(student), "{\"amount\":120,\"adminId\":1}").andExpect(status().is4xxClientError());
        approve(refundId, "120.01").andExpect(status().isUnprocessableEntity());
        approve(refundId, "0").andExpect(status().isBadRequest());
        approve(refundId, "120").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.approvedBy").value(ADMIN));
        approve(refundId, "120").andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select sum(amount) from vendor_wallet_entries where payment_id = ?", BigDecimal.class, paymentId))
                .isEqualByComparingTo("0");

        // The gateway accepted it, but it is not refunded until the gateway says processed.
        when(gateway.createRefund(eq(gatewayPayment), isNull(), anyString(), anyString()))
                .thenReturn(refund("rfnd_" + refundId, gatewayPayment, GatewayRefund.State.PENDING));
        refundService.process(refundId);
        refundService.process(refundId); // not due again
        refundStatus(student, refundId, "PROCESSING");
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCESS");
        verify(gateway, times(1)).createRefund(eq(gatewayPayment), any(), anyString(), anyString());

        refundWebhook("evt_rp_" + refundId, refund("rfnd_" + refundId, gatewayPayment, GatewayRefund.State.PROCESSED));
        refundWebhook("evt_rp_" + refundId, refund("rfnd_" + refundId, gatewayPayment, GatewayRefund.State.PROCESSED));
        refundWebhook("evt_rp2_" + refundId, refund("rfnd_" + refundId, gatewayPayment, GatewayRefund.State.PROCESSED));
        refundWebhook("evt_rp3_" + refundId, refund("rfnd_" + refundId, gatewayPayment, GatewayRefund.State.FAILED)); // out of order
        refundStatus(student, refundId, "SUCCESSFUL");
        assertThat(paymentStatus(paymentId)).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("select refunded_amount from payments where id = ?", BigDecimal.class, paymentId)).isEqualByComparingTo("120");
        assertThat(count("select count(*) from payment_transactions where payment_id = ? and type = 'REFUND' and status = 'SUCCESS'", paymentId)).isEqualTo(1);
        eligibility(student, bookingId).andExpect(jsonPath("$.code").value("ALREADY_REFUNDED"));

        // History: student and partner (own hall only) without internals, admin with the audit trail.
        send(get("/api/refunds/me"), bearer(student), null).andExpect(jsonPath("$.totalElements").value(1));
        send(get("/api/refunds/{id}", refundId), bearer(user()), null).andExpect(status().isNotFound());
        send(get("/api/vendors/me/refunds"), TestTokens.bearer(vendorId, "VENDOR"), null).andExpect(jsonPath("$.content[0].id").value(refundId))
                .andExpect(jsonPath("$.content[0].adminNote").doesNotExist());
        long otherVendor = IDS.incrementAndGet();
        approvedVendor(otherVendor);
        send(get("/api/vendors/me/refunds/{id}", refundId), TestTokens.bearer(otherVendor, "VENDOR"), null).andExpect(status().isNotFound());
        internal(get("/internal/refunds/{id}", refundId), null).andExpect(jsonPath("$.history.length()").value(4))
                .andExpect(jsonPath("$.history[1].actorType").value("ADMIN")).andExpect(jsonPath("$.history[1].actorId").value(ADMIN));
        internal(get("/internal/refunds/summary"), null).andExpect(jsonPath("$.byStatus.SUCCESSFUL.count").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
    }

    @Test
    void aFailedRefundCanBeRetriedWithoutPayingTwiceAndAnUnclearOneIsLookedUpFirst() throws Exception {
        long student = user();
        String gatewayPayment = "pay_x" + shortId();
        long bookingId = paidBooking(student, seatId, 15, gatewayPayment);
        cancelBooking(student, bookingId);
        long refundId = json(requestRefund(student, bookingId)).path("id").asLong();
        internal(post("/internal/refunds/{id}/retry", refundId), "{\"adminId\":1}").andExpect(status().isConflict());
        approve(refundId, "50").andExpect(status().isOk()); // the admin's decision, not a built-in percentage

        // Refused by the gateway: FAILED, visible as such, still owed.
        when(gateway.createRefund(eq(gatewayPayment), any(), anyString(), anyString())).thenReturn(GatewayRefund.builder()
                .gatewayPaymentId(gatewayPayment).state(GatewayRefund.State.FAILED).failureReason("Insufficient balance").build());
        refundService.process(refundId);
        refundStatus(student, refundId, "FAILED");
        internal(get("/internal/refunds/{id}", refundId), null).andExpect(jsonPath("$.failureReason").value("Insufficient balance"));
        assertThat(refundService.findDueIds()).doesNotContain(refundId);

        // Retried; this time the response is lost after the gateway created it.
        internal(post("/internal/refunds/{id}/retry", refundId), "{\"adminId\":1}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        when(gateway.createRefund(eq(gatewayPayment), any(), anyString(), anyString()))
                .thenThrow(new PaymentException(PaymentErrorCode.PAYMENT_GATEWAY_ERROR, "timeout"));
        refundService.process(refundId);
        refundStatus(student, refundId, "PROCESSING");
        verify(gateway, times(2)).createRefund(eq(gatewayPayment), any(), anyString(), anyString());

        // The next look finds it, and no third one is created.
        when(gateway.findRefund(eq(gatewayPayment), anyString(), any()))
                .thenReturn(Optional.of(refund("rfnd_x" + refundId, gatewayPayment, GatewayRefund.State.PROCESSED)));
        jdbc.update("update payment_refunds set next_check_at = now() - interval '1' second where id = ?", refundId);
        refundService.process(refundId);
        verify(gateway, times(2)).createRefund(eq(gatewayPayment), any(), anyString(), anyString());
        refundStatus(student, refundId, "SUCCESSFUL");
        // Partial: the payment stays SUCCESS with 50 of 120 returned, and the hall gives back the same share.
        assertThat(jdbc.queryForObject("select refunded_amount from payments where booking_id = ?", BigDecimal.class, bookingId)).isEqualByComparingTo("50");
        assertThat(jdbc.queryForObject("select status from payments where booking_id = ?", String.class, bookingId)).isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject("select amount from vendor_wallet_entries where booking_id = ? and type = 'BOOKING_REFUND'", BigDecimal.class, bookingId))
                .isEqualByComparingTo("-50.00");
    }

    @Test
    void rejectionIsFinalForTheStudentButAnAdminMayStillRefund() throws Exception {
        long student = user();
        long bookingId = paidBooking(student, seatId, 16, "pay_j" + shortId());
        cancelBooking(student, bookingId);
        long refundId = json(requestRefund(student, bookingId)).path("id").asLong();
        internal(post("/internal/refunds/{id}/reject", refundId), "{\"adminId\":1}").andExpect(status().isBadRequest()); // a reason is required
        internal(post("/internal/refunds/{id}/reject", refundId), "{\"adminId\":1,\"reason\":\"Cancelled too late\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        eligibility(student, bookingId).andExpect(jsonPath("$.code").value("REQUEST_REJECTED"))
                .andExpect(jsonPath("$.refund.rejectionReason").value("Cancelled too late"));
        requestRefund(student, bookingId).andExpect(status().isUnprocessableEntity());
        approve(refundId, "10").andExpect(status().isConflict());

        internal(get("/internal/refunds/eligibility").param("bookingId", bookingId + ""), null).andExpect(jsonPath("$.eligible").value(true));
        String initiate = "{\"bookingId\":" + bookingId + ",\"amount\":60,\"reason\":\"Goodwill\",\"adminId\":1}";
        internal(post("/internal/refunds"), initiate).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.source").value("ADMIN"));
        internal(post("/internal/refunds"), initiate).andExpect(status().isConflict());
    }

    @Test
    void whatWasNotPaidOnlineCannotBeRefunded() throws Exception {
        long unpaid = user();
        long b1 = book(unpaid, seatId, 17, null).path("id").asLong();
        cancelBooking(unpaid, b1);
        eligibility(unpaid, b1).andExpect(jsonPath("$.eligible").value(false)).andExpect(jsonPath("$.code").value("NO_PAYMENT"));

        long atHall = user();
        long b2 = book(atHall, seatId, 18, null).path("id").asLong();
        JsonNode p = pay(atHall, b2, "PAY_AT_HALL");
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        send(post("/api/payments/pay-at-hall/verify-qr"), vendor, "{\"qrToken\":\"" + p.path("qrPayload").asText() + "\"}").andExpect(status().isOk());
        send(post("/api/payments/pay-at-hall/{id}/confirm", p.path("paymentId").asLong()), vendor, null).andExpect(status().isOk());
        cancelBooking(atHall, b2);
        eligibility(atHall, b2).andExpect(jsonPath("$.code").value("PAID_AT_HALL")).andExpect(jsonPath("$.message").value(containsString("hall")));
        internal(post("/internal/refunds"), "{\"bookingId\":" + b2 + ",\"amount\":10,\"reason\":\"x\",\"adminId\":1}").andExpect(status().isUnprocessableEntity());
        verify(gateway, never()).createRefund(anyString(), any(), anyString(), anyString());
    }

    // ── Cancellation and refund rules ───────────────────────────────────────

    @Test
    void theAdminsRulesDecideWhoMayCancelAndAskButNeverTheAmount() throws Exception {
        try {
            internal(get("/internal/refunds/policy"), null).andExpect(jsonPath("$.studentCancellationEnabled").value(true))
                    .andExpect(jsonPath("$.cancelMinNoticeHours").value(0)).andExpect(jsonPath("$.refundRequestsEnabled").value(true))
                    .andExpect(jsonPath("$.refundRequestWindowDays").isEmpty());
            for (String bad : List.of(policyBody(true, -1, true, 0, "null"), policyBody(true, 0, true, 0, "0"), policyBody(true, 0, true, 9999, "null"), "{\"adminId\":1}")) {
                internal(put("/internal/refunds/policy"), bad).andExpect(status().isBadRequest());
            }
            send(put("/internal/refunds/policy"), bearer(user()), policyBody(false, 0, true, 0, "null")).andExpect(status().is4xxClientError());

            long student = user();
            long near = paidBooking(student, seatId, 2, "pay_n" + shortId());
            long far = paidBooking(student, seatId, 20, "pay_f" + shortId());

            policy(false, 0, true, 0, "null");
            eligibility(student, near).andExpect(jsonPath("$.cancellation.allowed").value(false)).andExpect(jsonPath("$.cancellation.code").value("CANCELLATION_DISABLED"));
            cancelRefused(student, near, "CANCELLATION_DISABLED");
            // Giving up a seat that was never paid for is always possible.
            long unpaid = user();
            cancelBooking(unpaid, book(unpaid, secondSeatId, 2, null).path("id").asLong());

            policy(true, 72, true, 0, "null");
            cancelRefused(student, near, "CANCELLATION_TOO_LATE");
            eligibility(student, near).andExpect(jsonPath("$.cancellation.message").value(containsString("3 days")));
            eligibility(student, far).andExpect(jsonPath("$.cancellation.allowed").value(true))
                    .andExpect(jsonPath("$.cancellation.refundOutlook").value(containsString("You can request a refund")));

            // Cancelling late is allowed, but then there is no refund; the student is told before cancelling.
            policy(true, 0, true, 72, "7");
            eligibility(student, near).andExpect(jsonPath("$.cancellation.allowed").value(true))
                    .andExpect(jsonPath("$.cancellation.refundOutlook").value(containsString("cannot request a refund")));
            cancelBooking(student, near);
            eligibility(student, near).andExpect(jsonPath("$.eligible").value(false)).andExpect(jsonPath("$.code").value("CANCELLED_TOO_LATE"));
            requestRefund(student, near).andExpect(status().isUnprocessableEntity());

            cancelBooking(student, far);
            // Stricter rules made later do not apply to a booking cancelled before.
            policy(true, 0, true, 2160, "1");
            eligibility(student, far).andExpect(jsonPath("$.eligible").value(true)).andExpect(jsonPath("$.cancellation").isEmpty());
            policy(true, 0, false, 0, "null");
            eligibility(student, far).andExpect(jsonPath("$.code").value("REFUND_REQUESTS_DISABLED"));
            requestRefund(student, far).andExpect(status().isUnprocessableEntity());
            policy(true, 0, true, 0, "null");
            // An admin sees which rule is missed and can only go past it knowingly, still never above what was paid.
            internal(get("/internal/refunds/eligibility").param("bookingId", near + ""), null)
                    .andExpect(jsonPath("$.eligible").value(true)).andExpect(jsonPath("$.outsideRules").value(true));
            initiate(near, "50", false).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("REFUND_OUTSIDE_RULES"));
            initiate(near, "120.01", true).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("INVALID_REFUND_AMOUNT"));
            initiate(near, "50", true).andExpect(status().isCreated()).andExpect(jsonPath("$.amount").value(50.0))
                    .andExpect(jsonPath("$.history[0].note").value(containsString("exception to the refund rules (CANCELLED_TOO_LATE)")));

            // Asked too long after cancelling.
            jdbc.update("update bookings set cancelled_at = (select max(effective_from) from cancellation_policies where refund_min_notice_hours = 72) where id = ?", far);
            eligibility(student, far).andExpect(jsonPath("$.eligible").value(true));
            jdbc.update("update cancellation_policies set effective_from = effective_from - interval '8' day");
            jdbc.update("update bookings set cancelled_at = (select max(effective_from) from cancellation_policies where refund_min_notice_hours = 72) where id = ?", far);
            eligibility(student, far).andExpect(jsonPath("$.code").value("REQUEST_WINDOW_OVER"));
        } finally {
            jdbc.update("delete from cancellation_policies");
        }
    }

    @Test
    void afterATransferOnlyThePersonWhoPaidCanAskForTheRefund() throws Exception {
        long payer = user();
        long holder = user();
        long bookingId = paidBooking(payer, seatId, 22, "pay_t" + shortId());
        jdbc.update("update bookings set user_id = ? where id = ?", holder, bookingId); // what an approved transfer does
        eligibility(holder, bookingId).andExpect(jsonPath("$.cancellation.refundOutlook").value(containsString("Only the person who paid")));
        eligibility(payer, bookingId).andExpect(jsonPath("$.code").value("BOOKING_NOT_CANCELLED")).andExpect(jsonPath("$.cancellation").isEmpty());
        cancelBooking(holder, bookingId);

        eligibility(holder, bookingId).andExpect(jsonPath("$.eligible").value(false)).andExpect(jsonPath("$.code").value("NOT_THE_PAYER"))
                .andExpect(jsonPath("$.maxAmount").isEmpty());
        requestRefund(holder, bookingId).andExpect(status().isUnprocessableEntity());
        requestRefund(user(), bookingId).andExpect(status().isNotFound());
        eligibility(payer, bookingId).andExpect(jsonPath("$.eligible").value(true)).andExpect(jsonPath("$.maxAmount").value(120.0));
        requestRefund(payer, bookingId).andExpect(status().isCreated());
        eligibility(holder, bookingId).andExpect(jsonPath("$.refund").isEmpty());
        send(get("/api/refunds/me"), bearer(payer), null).andExpect(jsonPath("$.totalElements").value(1));
        send(get("/api/refunds/me"), bearer(holder), null).andExpect(jsonPath("$.totalElements").value(0));
    }

    // ── Coupons and automatic offers ────────────────────────────────────────

    @Test
    void aCouponReplacesAnOfferUnlessTheAdminAllowedBoth() throws Exception {
        long student = user();
        String big = coupon("FIXED", "50", "");
        String small = coupon("FIXED", "30", "");
        // Not allowed: the better one wins, never both. 120 - 30 (offer) = 90.
        when(adminServiceClient.liveOffers()).thenReturn(List.of(offer(1, "Welcome", "30", false)));
        quote(student, null).andExpect(jsonPath("$.totalPrice").value(90.0)).andExpect(jsonPath("$.replacedOfferTitle").isEmpty());
        quote(student, big).andExpect(jsonPath("$.totalPrice").value(70.0)).andExpect(jsonPath("$.discountAmount").value(50.0))
                .andExpect(jsonPath("$.offerTitle").isEmpty()).andExpect(jsonPath("$.replacedOfferTitle").value("Welcome"));
        send(post("/api/bookings/quote"), bearer(student), body(seatId, 24, 1, small)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("COUPON_NOT_COMBINABLE"));

        // On a held booking: applying replaces the offer, removing brings it back, whatever happened to the offer since.
        long bookingId = book(student, seatId, 24, null).path("id").asLong();
        when(adminServiceClient.liveOffers()).thenReturn(List.of());
        send(put("/api/bookings/{id}/coupon", bookingId), bearer(student), "{\"code\":\"" + small + "\"}").andExpect(status().isUnprocessableEntity());
        send(put("/api/bookings/{id}/coupon", bookingId), bearer(student), "{\"code\":\"" + big + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalPrice").value(70.0)).andExpect(jsonPath("$.replacedOfferTitle").value("Welcome"));
        assertThat(jdbc.queryForMap("select original_amount, final_amount from coupon_redemptions where booking_id = ?", bookingId).values())
                .extracting(v -> ((BigDecimal) v).intValue()).containsExactly(120, 70);
        send(delete("/api/bookings/{id}/coupon", bookingId), bearer(student), null).andExpect(jsonPath("$.totalPrice").value(90.0))
                .andExpect(jsonPath("$.offerTitle").value("Welcome"));

        // Allowed for one offer only: that one stacks (120 - 10 - 30), and the better one still applies without a coupon.
        when(adminServiceClient.liveOffers()).thenReturn(List.of(offer(1, "Welcome", "30", false), offer(2, "Stack", "10", true)));
        long other = user();
        quote(other, null, 25).andExpect(jsonPath("$.totalPrice").value(90.0)).andExpect(jsonPath("$.offerTitle").value("Welcome"));
        JsonNode stacked = book(other, secondSeatId, 24, small);
        assertThat(stacked.path("totalPrice").decimalValue()).isEqualByComparingTo("80");
        assertThat(stacked.path("discountAmount").decimalValue()).isEqualByComparingTo("40");
        assertThat(stacked.path("couponDiscount").decimalValue()).isEqualByComparingTo("30");
        assertThat(stacked.path("offerTitle").asText()).isEqualTo("Stack");
        send(delete("/api/bookings/{id}/coupon", stacked.path("id").asLong()), bearer(other), null)
                .andExpect(jsonPath("$.totalPrice").value(90.0)).andExpect(jsonPath("$.offerTitle").value("Welcome"));

        when(adminServiceClient.liveOffers()).thenReturn(List.of(offer(1, "Welcome", "30", true)));
        quote(user(), small, 26).andExpect(jsonPath("$.totalPrice").value(60.0)).andExpect(jsonPath("$.offerTitle").value("Welcome"))
                .andExpect(jsonPath("$.replacedOfferTitle").isEmpty());
    }

    @Test
    void theSeatsOfOneGroupPaymentAreRefundedOneByOneUpToTheWholeAndTheCouponStaysUsed() throws Exception {
        String code = coupon("FIXED", "20", "");
        long student = user();
        LocalDate day = day(19);
        JsonNode group = json(send(post("/api/bookings/group"), bearer(student), "{\"studyHallId\":" + hallId + ",\"seatIds\":["
                + seatId + "," + secondSeatId + "],\"startDate\":\"" + day + "\",\"endDate\":\"" + day + "\",\"couponCode\":\"" + code + "\"}")).path("group");
        String gatewayPayment = "pay_gr" + shortId();
        JsonNode payment = pay(student, group.path("primaryBookingId").asLong(), "ONLINE");
        webhook("evt_gr_" + shortId(), gatewayStatus(GatewayPaymentState.SUCCESS, payment.path("gatewayOrderId").asText(), gatewayPayment, "220"));
        when(gateway.createRefund(eq(gatewayPayment), any(), anyString(), anyString()))
                .thenAnswer(inv -> refund("rfnd_" + shortId(), gatewayPayment, GatewayRefund.State.PROCESSED));

        for (JsonNode seat : group.path("seats")) {
            long bookingId = seat.path("bookingId").asLong();
            cancelBooking(student, bookingId);
            long refundId = json(requestRefund(student, bookingId).andExpect(status().isCreated())).path("id").asLong();
            approve(refundId, "110").andExpect(status().isOk());
            refundService.process(refundId);
            refundStatus(student, refundId, "SUCCESSFUL");
        }
        verify(gateway, times(2)).createRefund(eq(gatewayPayment), eq(new BigDecimal("110.00")), anyString(), anyString());
        long paymentId = payment.path("paymentId").asLong();
        assertThat(paymentStatus(paymentId)).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("select sum(amount) from vendor_wallet_entries where payment_id = ?", BigDecimal.class, paymentId)).isEqualByComparingTo("0");
        assertThat(uses(code, "REDEEMED")).as("a used coupon is not given back by a refund").isEqualTo(1);
    }

    @Test
    void aWebhookForAnUnknownRefundOrWithABadSignatureChangesNothing() throws Exception {
        refundWebhook("evt_u_" + shortId(), refund("rfnd_dashboard", "pay_unknown", GatewayRefund.State.PROCESSED));
        when(gateway.verifyAndParseWebhook(eq("forged"), any())).thenReturn(WebhookVerificationResult.builder().signatureValid(false).build());
        mvc.perform(post("/api/payments/webhook").content("forged").header("X-Razorpay-Signature", "nope")).andExpect(status().isUnauthorized());
    }

    @Test
    void aTwoMonthPlanFromTheEndOfAMonthIsPricedAsTwoMonths() {
        LocalDate start = LocalDate.of(2026, 12, 29);
        assertThat(com.spacz.studyhall.entity.Booking.units(com.spacz.studyhall.entity.BookingPlan.MONTHLY, start, start.plusMonths(2).minusDays(1))).isEqualTo(2);
        for (LocalDate d = LocalDate.of(2027, 1, 1); d.getYear() == 2027; d = d.plusDays(1)) {
            for (int months = 1; months <= 12; months++) {
                assertThat(com.spacz.studyhall.entity.Booking.units(com.spacz.studyhall.entity.BookingPlan.MONTHLY, d, d.plusMonths(months).minusDays(1)))
                        .as(d + " + " + months).isEqualTo(months);
            }
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private long[] liveHall(long owner) throws Exception {
        approvedVendor(owner);
        String vendor = TestTokens.bearer(owner, "VENDOR");
        long hall = id(send(post("/api/studyhalls"), vendor, """
                {"name":"Hall %d","addressLine":"Road 1","city":"Hyderabad","state":"Telangana",
                 "pricePerDay":120.00,"openingTime":"06:00","closingTime":"22:00"}""".formatted(owner)), "id");
        JsonNode seats = json(send(post("/api/studyhalls/{id}/blocks", hall), vendor,
                "{\"name\":\"Main\",\"totalRows\":1,\"totalColumns\":2,\"dailyPrice\":120.00}")).path("seats");
        send(post("/api/studyhalls/{id}/submit", hall), vendor, null).andExpect(status().isOk());
        internal(patch("/internal/studyhalls/{id}/status", hall), "{\"action\":\"APPROVE\"}").andExpect(status().isOk());
        return new long[]{hall, seats.get(0).path("id").asLong(), seats.get(1).path("id").asLong()};
    }

    private static long user() {
        return IDS.incrementAndGet();
    }

    private static String bearer(long user) {
        return TestTokens.bearer(user, "USER");
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static LocalDate day(int ahead) {
        return LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(ahead);
    }

    private String body(long seat, int ahead, int days, String code) {
        return "{\"studyHallId\":" + hallId + ",\"seatId\":" + seat + ",\"startDate\":\"" + day(ahead) + "\",\"endDate\":\""
                + day(ahead + days - 1) + "\"" + (code == null ? "" : ",\"couponCode\":\"" + code + "\"") + "}";
    }

    private ResultActions bookAttempt(long student, long seat, int ahead, String code) throws Exception {
        return send(post("/api/bookings"), bearer(student), body(seat, ahead, 1, code));
    }

    private JsonNode book(long student, long seat, int ahead, String code) throws Exception {
        return json(bookAttempt(student, seat, ahead, code).andExpect(status().isCreated()));
    }

    private void refused(long student, String code, String error) throws Exception {
        bookAttempt(student, seatId, 8, code).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value(error));
    }

    private JsonNode pay(long student, long bookingId, String method) throws Exception {
        return json(send(post("/api/payments"), bearer(student), "{\"bookingId\":" + bookingId + ",\"paymentMethod\":\"" + method + "\"}")
                .andExpect(status().isCreated()));
    }

    private long paidBooking(long student, long seat, int ahead, String gatewayPaymentId) throws Exception {
        long bookingId = book(student, seat, ahead, null).path("id").asLong();
        JsonNode payment = pay(student, bookingId, "ONLINE");
        webhook("evt_p_" + shortId(), gatewayStatus(GatewayPaymentState.SUCCESS, payment.path("gatewayOrderId").asText(), gatewayPaymentId, "120"));
        assertThat(bookingStatus(bookingId)).isEqualTo("CONFIRMED");
        return bookingId;
    }

    private void cancelBooking(long student, long bookingId) throws Exception {
        send(post("/api/bookings/{id}/cancel", bookingId), bearer(student), null).andExpect(status().isOk());
    }

    private void cancelRefused(long student, long bookingId, String error) throws Exception {
        send(post("/api/bookings/{id}/cancel", bookingId), bearer(student), null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value(error));
        assertThat(bookingStatus(bookingId)).isEqualTo("CONFIRMED");
    }

    private static String policyBody(boolean cancel, int cancelHours, boolean requests, int refundHours, String windowDays) {
        return "{\"studentCancellationEnabled\":" + cancel + ",\"cancelMinNoticeHours\":" + cancelHours + ",\"refundRequestsEnabled\":"
                + requests + ",\"refundMinNoticeHours\":" + refundHours + ",\"refundRequestWindowDays\":" + windowDays + ",\"adminId\":" + ADMIN + "}";
    }

    private void policy(boolean cancel, int cancelHours, boolean requests, int refundHours, String windowDays) throws Exception {
        internal(put("/internal/refunds/policy"), policyBody(cancel, cancelHours, requests, refundHours, windowDays)).andExpect(status().isOk())
                .andExpect(jsonPath("$.changedBy").value(ADMIN));
    }

    private ResultActions initiate(long bookingId, String amount, boolean outsideRules) throws Exception {
        return internal(post("/internal/refunds"), "{\"bookingId\":" + bookingId + ",\"amount\":" + amount
                + ",\"reason\":\"Goodwill\",\"adminId\":" + ADMIN + ",\"outsideRules\":" + outsideRules + "}");
    }

    private static OfferDto offer(long id, String title, String rupees, boolean stacking) {
        return new OfferDto(id, title, "FLAT", new BigDecimal(rupees), null, null, "ANY", false, null, null, "ALL_USERS", List.of(), stacking);
    }

    private ResultActions quote(long student, String code) throws Exception {
        return quote(student, code, 24);
    }

    private ResultActions quote(long student, String code, int ahead) throws Exception {
        return send(post("/api/bookings/quote"), bearer(student), body(seatId, ahead, 1, code)).andExpect(status().isOk());
    }

    private ResultActions eligibility(long student, long bookingId) throws Exception {
        return send(get("/api/refunds/eligibility").param("bookingId", bookingId + ""), bearer(student), null);
    }

    private ResultActions requestRefund(long student, long bookingId) throws Exception {
        return send(post("/api/refunds"), bearer(student), "{\"bookingId\":" + bookingId + ",\"reason\":\"Plans changed\"}");
    }

    private ResultActions approve(long refundId, String amount) throws Exception {
        return internal(post("/internal/refunds/{id}/approve", refundId), "{\"amount\":" + amount + ",\"adminId\":" + ADMIN + "}");
    }

    private void refundStatus(long student, long refundId, String expected) throws Exception {
        send(get("/api/refunds/{id}", refundId), bearer(student), null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value(expected));
    }

    private String couponBody(String code, String type, String value, String extra) {
        Instant now = Instant.now();
        return "{\"code\":\"" + code + "\",\"title\":\"Test\",\"discountType\":\"" + type + "\",\"discountValue\":" + value
                + ",\"startsAt\":\"" + now.minus(1, ChronoUnit.DAYS) + "\",\"expiresAt\":\"" + now.plus(5, ChronoUnit.DAYS) + "\""
                + (extra.isEmpty() ? "" : "," + extra) + "}";
    }

    private String coupon(String type, String value, String extra) throws Exception {
        String code = "T" + shortId().toUpperCase();
        internal(post("/internal/coupons"), couponBody(code, type, value, extra)).andExpect(status().isCreated());
        return code;
    }

    private long couponId(String code) {
        return jdbc.queryForObject("select id from coupons where code = ?", Long.class, code);
    }

    private long uses(String code, String status) {
        return count("select count(*) from coupon_redemptions where coupon_code = ? and status = ?", code, status);
    }

    private static GatewayStatusResult gatewayStatus(GatewayPaymentState state, String order, String paymentId, String amount) {
        return GatewayStatusResult.builder().state(state).gatewayOrderId(order).gatewayPaymentId(paymentId)
                .amount(amount == null ? null : new BigDecimal(amount)).currency("INR").build();
    }

    private static GatewayRefund refund(String id, String paymentId, GatewayRefund.State state) {
        return GatewayRefund.builder().gatewayRefundId(id).gatewayPaymentId(paymentId).state(state).build();
    }

    private void webhook(String eventId, GatewayStatusResult status) throws Exception {
        deliver(eventId, WebhookVerificationResult.builder().signatureValid(true).gatewayEventId(eventId)
                .eventType("payment.update").status(status).rawJson("{}").build());
    }

    private void refundWebhook(String eventId, GatewayRefund refund) throws Exception {
        deliver(eventId, WebhookVerificationResult.builder().signatureValid(true).gatewayEventId(eventId).eventType("refund.update")
                .status(GatewayStatusResult.unknown(null)).refund(refund).rawJson("{}").build());
    }

    private void deliver(String eventId, WebhookVerificationResult result) throws Exception {
        String raw = "{\"e\":\"" + eventId + "\"}";
        when(gateway.verifyAndParseWebhook(eq(raw), eq("sig"))).thenReturn(result);
        mvc.perform(post("/api/payments/webhook").content(raw).header("X-Razorpay-Signature", "sig")).andExpect(status().isOk());
    }

    private String bookingStatus(long id) {
        return jdbc.queryForObject("select status from bookings where id = ?", String.class, id);
    }

    private String paymentStatus(long id) {
        return jdbc.queryForObject("select status from payments where id = ?", String.class, id);
    }

    private boolean isTrue(String sql, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, args));
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }
}
