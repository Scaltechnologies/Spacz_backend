package com.spacz.studyhall;

import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.coupon.Coupon;
import com.spacz.studyhall.coupon.CouponAdminService;
import com.spacz.studyhall.coupon.CouponViews;
import com.spacz.studyhall.dto.booking.BookingResponse;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.payment.gateway.GatewayRefund;
import com.spacz.studyhall.refund.RefundQueryService;
import com.spacz.studyhall.refund.RefundService;
import org.springframework.data.domain.PageRequest;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import com.spacz.studyhall.dto.booking.CreateBookingRequest;
import com.spacz.studyhall.dto.hall.CreateStudyHallRequest;
import com.spacz.studyhall.dto.seat.CreateBlockRequest;
import com.spacz.studyhall.dto.vendor.CreateVendorProfileRequest;
import com.spacz.studyhall.dto.vendor.VendorProfileRequest;
import com.spacz.studyhall.entity.BookingPlan;
import com.spacz.studyhall.entity.StatusAction;
import com.spacz.studyhall.payment.dto.PaymentRequests.CreatePaymentRequest;
import com.spacz.studyhall.payment.dto.PaymentRequests.VerifyPaymentRequest;
import com.spacz.studyhall.payment.dto.PaymentResponse;
import com.spacz.studyhall.payment.enums.PaymentMethod;
import com.spacz.studyhall.payment.enums.PaymentMode;
import com.spacz.studyhall.payment.gateway.CreateOrderCommand;
import com.spacz.studyhall.payment.gateway.GatewayOrder;
import com.spacz.studyhall.payment.gateway.GatewayPaymentState;
import com.spacz.studyhall.payment.gateway.GatewayStatusResult;
import com.spacz.studyhall.payment.gateway.PaymentGateway;
import com.spacz.studyhall.payment.gateway.PaymentModeConfigClient;
import com.spacz.studyhall.payment.gateway.WebhookVerificationResult;
import com.spacz.studyhall.payment.service.PaymentService;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.security.Role;
import com.spacz.studyhall.service.BookingService;
import com.spacz.studyhall.service.SeatingService;
import com.spacz.studyhall.service.StudyHallAdminService;
import com.spacz.studyhall.service.StudyHallManagementService;
import com.spacz.studyhall.service.VendorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** Seat, coupon and refund races on a real PostgreSQL 16, with V24-V26 applied and the JPA mapping validated against them. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "spacz.security.jwt.secret=test-only-jwt-secret-for-automated-tests-0123456789",
        "spacz.security.internal.api-key=test-internal-api-key-0123456789",
        "spacz.booking.lifecycle-initial-delay-ms=3600000",
        "spacz.payment.jobs.initial-delay-ms=3600000",
        "spacz.notifications.enabled=false",
        "spacz.payment.refund.enabled=true"
})
class CouponRefundRacePostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final AtomicLong IDS = new AtomicLong(970_000);

    @Autowired
    private VendorService vendorService;
    @Autowired
    private StudyHallManagementService hallService;
    @Autowired
    private SeatingService seatingService;
    @Autowired
    private StudyHallAdminService adminService;
    @Autowired
    private BookingService bookingService;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private RefundService refundService;
    @Autowired
    private RefundQueryService refundQueries;
    @Autowired
    private CouponAdminService couponAdmin;
    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private UserServiceClient userServiceClient;
    @MockitoBean
    private PaymentGateway gateway;
    @MockitoBean
    private PaymentModeConfigClient modeClient;

    @BeforeEach
    void stubs() {
        when(modeClient.getCurrentMode()).thenReturn(PaymentMode.BOTH);
        when(gateway.getProviderName()).thenReturn("RAZORPAY");
        when(gateway.getPublicKeyId()).thenReturn("rzp_test_public");
        when(gateway.createOrder(any(CreateOrderCommand.class))).thenAnswer(inv -> GatewayOrder.builder()
                .gatewayOrderId("order_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)).build());
        when(gateway.verifyCheckoutSignature(anyString(), anyString(), anyString())).thenReturn(true);
    }

    @Test
    void concurrentBookingsNeverExceedACouponsLimit() throws Exception {
        long limited = coupon("LIMIT3", 3, null);
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            long[] hallSeat = liveHallWithOneSeat(IDS.incrementAndGet());
            long student = IDS.incrementAndGet();
            calls.add(() -> bookingService.create(student, request(hallSeat, 3, "LIMIT3")));
        }
        List<Object> results = runConcurrently(calls);
        assertThat(results).filteredOn(r -> !(r instanceof Exception)).hasSize(3);
        assertThat(results).filteredOn(r -> r instanceof Exception).allSatisfy(r -> assertThat((Exception) r)
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("fully used"));
        assertThat(count("select count(*) from coupon_redemptions where coupon_id = ? and status = 'RESERVED'", limited)).isEqualTo(3);
    }

    @Test
    void oneStudentCannotUseAOncePerStudentCouponTwiceAtTheSameTime() throws Exception {
        long once = coupon("ONCE", null, 1);
        long student = IDS.incrementAndGet();
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            long[] hallSeat = liveHallWithOneSeat(IDS.incrementAndGet());
            calls.add(() -> bookingService.create(student, request(hallSeat, 3, "ONCE")));
        }
        assertThat(runConcurrently(calls)).filteredOn(r -> !(r instanceof Exception)).hasSize(1);
        assertThat(count("select count(*) from coupon_redemptions where coupon_id = ?", once)).isEqualTo(1);
    }

    @Test
    void aReleasedPayAtHallSeatGoesToExactlyOneOfTheStudentsWaitingForIt() throws Exception {
        long[] hallSeat = liveHallWithOneSeat(IDS.incrementAndGet());
        long slow = IDS.incrementAndGet();
        long held = book(slow, hallSeat, 4);
        PaymentResponse payment = paymentService.createPayment(slow, new CreatePaymentRequest(held, PaymentMethod.PAY_AT_HALL), null);
        jdbc.update("update bookings set hold_expires_at = now() - interval '1 second' where id = ?", held);
        jdbc.update("update payments set expires_at = now() - interval '1 second' where id = ?", payment.paymentId());

        List<Callable<Object>> calls = new ArrayList<>();
        calls.add(() -> { paymentService.expirePayAtHallSession(payment.paymentId()); return "swept"; });
        calls.add(() -> { bookingService.expireHolds(100); return "swept"; });
        for (int i = 0; i < 6; i++) {
            long student = IDS.incrementAndGet();
            calls.add(() -> bookingService.create(student, request(hallSeat, 4, null)));
        }
        List<Object> results = runConcurrently(calls);
        assertThat(results).filteredOn(BookingResponse.class::isInstance).hasSize(1);
        assertThat(count("select count(*) from bookings where seat_id = ? and status in ('PENDING','CONFIRMED')", hallSeat[1])).isEqualTo(1);
        assertThat(count("select count(*) from booking_status_history where booking_id = ? and to_status = 'EXPIRED'", held)).isEqualTo(1);
        // Whichever sweep lost the race changed nothing; the next one closes the payment.
        paymentService.expirePayAtHallSession(payment.paymentId());
        assertThat(jdbc.queryForObject("select status from payments where id = ?", String.class, payment.paymentId())).isEqualTo("EXPIRED");
    }

    @Test
    void refundRequestsApprovalsWorkersAndWebhooksRacingPayOutOnce() throws Exception {
        long[] hallSeat = liveHallWithOneSeat(IDS.incrementAndGet());
        long student = IDS.incrementAndGet();
        coupon("REFUNDME", 5, 1);
        long bookingId = bookingService.create(student, request(hallSeat, 5, "REFUNDME")).id();
        PaymentResponse payment = paymentService.createPayment(student, new CreatePaymentRequest(bookingId, null), null);
        when(gateway.fetchOrderStatus(payment.gatewayOrderId())).thenReturn(GatewayStatusResult.builder()
                .state(GatewayPaymentState.SUCCESS).gatewayOrderId(payment.gatewayOrderId()).gatewayPaymentId("pay_rr").amount(payment.amount()).build());
        paymentService.verifyPayment(payment.paymentId(), student, new VerifyPaymentRequest(payment.gatewayOrderId(), "pay_rr", "sig"));
        bookingService.cancel(student, bookingId, null);

        assertThat(runConcurrently(repeat(6, () -> refundService.request(student, bookingId, "x"))))
                .filteredOn(r -> !(r instanceof Exception)).hasSize(1);
        long refundId = jdbc.queryForObject("select id from payment_refunds where booking_id = ?", Long.class, bookingId);
        assertThat(runConcurrently(repeat(6, () -> refundService.approve(refundId, 1L, payment.amount(), null))))
                .filteredOn(r -> !(r instanceof Exception)).hasSize(1);

        AtomicInteger created = new AtomicInteger();
        GatewayRefund done = GatewayRefund.builder().gatewayRefundId("rfnd_rr").gatewayPaymentId("pay_rr").state(GatewayRefund.State.PROCESSED).build();
        when(gateway.findRefund(anyString(), anyString(), any())).thenReturn(Optional.empty());
        when(gateway.createRefund(anyString(), any(), anyString(), anyString())).thenAnswer(inv -> {
            created.incrementAndGet();
            Thread.sleep(200);
            return done;
        });
        List<Callable<Object>> calls = repeat(5, () -> { refundService.process(refundId); return "ok"; });
        String reference = jdbc.queryForObject("select refund_reference from payment_refunds where id = ?", String.class, refundId);
        for (int i = 0; i < 3; i++) {
            String raw = "{\"r\":" + i + "}", event = "evt_rr_" + i;
            when(gateway.verifyAndParseWebhook(eq(raw), eq("sig"))).thenReturn(WebhookVerificationResult.builder().signatureValid(true)
                    .gatewayEventId(event).eventType("refund.processed").status(GatewayStatusResult.unknown(null)).rawJson(raw)
                    .refund(GatewayRefund.builder().gatewayRefundId("rfnd_rr").gatewayPaymentId("pay_rr").refundReference(reference)
                            .state(GatewayRefund.State.PROCESSED).build()).build());
            calls.add(() -> { Thread.sleep(100); paymentService.handleWebhook(raw, "sig"); return "ok"; });
        }
        assertThat(runConcurrently(calls)).allSatisfy(r -> assertThat(r).isEqualTo("ok"));
        assertThat(created).hasValue(1);
        assertThat(jdbc.queryForObject("select status from payment_refunds where id = ?", String.class, refundId)).isEqualTo("SUCCESSFUL");
        assertThat(jdbc.queryForObject("select refunded_amount from payments where id = ?", BigDecimal.class, payment.paymentId())).isEqualByComparingTo(payment.amount());
        assertThat(count("select count(*) from payment_transactions where payment_id = ? and type = 'REFUND'", payment.paymentId())).isEqualTo(1);
        assertThat(count("select count(*) from payment_refund_events where refund_id = ? and to_status = 'SUCCESSFUL'", refundId)).isEqualTo(1);
        // The queries only PostgreSQL can prove (null parameters, subqueries, grouping).
        assertThat(couponAdmin.search("refund", CouponViews.State.ACTIVE, hallSeat[0], PageRequest.of(0, 10)).content()).hasSize(1);
        assertThat(couponAdmin.adminRedemptions(null, null, null, PageRequest.of(0, 10)).content()).isNotEmpty();
        assertThat(refundQueries.mine(student, PageRequest.of(0, 10)).content()).hasSize(1);
        assertThat(refundQueries.search(new RefundQueryService.Filter(reference, null, null, null, null, null, null, LocalDate.now().minusDays(1), null),
                PageRequest.of(0, 10)).content()).hasSize(1);
        assertThat(refundQueries.summary().byStatus()).containsKey(com.spacz.studyhall.refund.RefundStatus.FAILED);
    }

    private long coupon(String code, Integer total, Integer perUser) {
        Instant now = Instant.now();
        return couponAdmin.create(new CouponViews.CouponRequest(code, "t", null, Coupon.DiscountType.FIXED, new BigDecimal("20"), null, null,
                now.minusSeconds(60), now.plusSeconds(3600), total, perUser, null, null, true, 1L)).id();
    }

    private static List<Callable<Object>> repeat(int times, Callable<Object> call) {
        return new ArrayList<>(java.util.Collections.nCopies(times, call));
    }

    private static CreateBookingRequest request(long[] hallSeat, int daysAhead, String code) {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(daysAhead);
        return new CreateBookingRequest(hallSeat[0], hallSeat[1], BookingPlan.DAILY, day, day, null, null, code);
    }

    private List<Object> runConcurrently(List<Callable<Object>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (Callable<Object> call : calls) {
            futures.add(pool.submit(() -> {
                go.await();
                try {
                    return call.call();
                } catch (Exception e) {
                    return e;
                }
            }));
        }
        go.countDown();
        List<Object> results = new ArrayList<>();
        for (Future<Object> f : futures) {
            results.add(f.get());
        }
        pool.shutdown();
        return results;
    }

    private long book(long student, long[] hallSeat, int daysAhead) {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(daysAhead);
        return bookingService.create(student, new CreateBookingRequest(hallSeat[0], hallSeat[1], BookingPlan.DAILY,
                day, day, null, null)).id();
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    /** {hallId, seatId} */
    private long[] liveHallWithOneSeat(long vendorId) {
        AuthenticatedUser vendor = new AuthenticatedUser(vendorId, "v" + vendorId + "@test.local", Role.VENDOR);
        vendorService.createFromRegistration(new CreateVendorProfileRequest(vendorId, vendor.email(), null, null, null, null));
        vendorService.updateMine(vendor, new VendorProfileRequest("Race Hall", "Owner", "+919999999999", null,
                "Road", "Hyderabad", null, null, null, null, null, null, null, null));
        vendorService.submit(vendor);
        vendorService.applyAction(vendorId, StatusAction.APPROVE, null);
        long hallId = hallService.create(vendor, new CreateStudyHallRequest("Hall " + vendorId, null, "Road", "Hyderabad",
                "Telangana", null, null, null, null, null, new BigDecimal("120.00"), null, null,
                LocalTime.of(6, 0), LocalTime.of(22, 0))).id();
        long seatId = seatingService.createBlock(vendorId, hallId,
                new CreateBlockRequest("Solo", 1, 1, null, null, null, null, null, null, null, null)).seats().get(0).id();
        hallService.submitForApproval(vendor, hallId);
        adminService.applyAction(hallId, StatusAction.APPROVE, null);
        return new long[]{hallId, seatId};
    }
}
