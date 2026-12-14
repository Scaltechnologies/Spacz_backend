package com.spacz.studyhall;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.client.dto.UserSummaryDto;
import com.spacz.studyhall.exception.SpaczException;
import com.spacz.studyhall.notify.NotificationEvent;
import com.spacz.studyhall.payment.enums.PaymentMode;
import com.spacz.studyhall.payment.gateway.PaymentModeConfigClient;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.security.Role;
import com.spacz.studyhall.service.EnrollmentService;
import com.spacz.studyhall.support.ApiTestSupport;
import com.spacz.studyhall.support.TestTokens;
import com.spacz.studyhall.transfer.BookingTransferService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Seat membership transfers end to end: recipient checks, request, cancel, reject, approve (ownership moves, nothing
 * else changes), authorization, repeated transfers and the permanent chain, rollback and concurrent approvals.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@RecordApplicationEvents
class MembershipTransferApiTest extends ApiTestSupport {

    private static final String ADMIN = TestTokens.bearer(1, "ADMIN");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    // Students: A holds bookings, B and C receive them, D exists only for clash checks.
    private static final Map<String, UserSummaryDto> ACCOUNTS = Map.of(
            "SPZ00A0001", new UserSummaryDto(95_901L, "Rahul", "Kumar", "rahul@test.local", "+919800000001", "Hyderabad", "SPZ00A0001", null),
            "SPZ00B0002", new UserSummaryDto(95_902L, "Priya", "Sharma", "priya@test.local", "+919800000002", "Hyderabad", "SPZ00B0002", null),
            "SPZ00C0003", new UserSummaryDto(95_903L, "Arjun", "Rao", "arjun@test.local", "+919800000003", "Hyderabad", "SPZ00C0003", null));
    private static final long A = 95_901, B = 95_902, C = 95_903;

    @MockitoBean
    private UserServiceClient userServiceClient;
    @MockitoBean
    private PaymentModeConfigClient modeClient;
    @MockitoSpyBean
    private EnrollmentService enrollmentService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BookingTransferService transferService;
    @Autowired
    private ApplicationEvents events;

    @BeforeEach
    void accounts() {
        when(modeClient.getCurrentMode()).thenReturn(PaymentMode.BOTH);
        when(userServiceClient.findBySpaczId(anyString())).thenAnswer(inv -> {
            UserSummaryDto found = ACCOUNTS.get((String) inv.getArgument(0));
            if (found == null) {
                throw new SpaczException(HttpStatus.NOT_FOUND, "NOT_FOUND", "No student has that SPACZ ID");
            }
            return found;
        });
        when(userServiceClient.findUsers(anyCollection())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            return ACCOUNTS.values().stream().filter(u -> ids.contains(u.userId())).toList();
        });
    }

    @Test
    void studentTransfersAConfirmedBookingAndTheHallApprovesIt() throws Exception {
        long vendorId = 95_101;
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        Hall hall = liveHall(vendorId, "Transfer Hall Madhapur");
        LocalDate start = today().plusDays(2), end = start.plusDays(9);
        long bookingId = confirmedBooking(A, hall, hall.seats.get(0), start, end);
        JsonNode before = json(send(get("/api/bookings/{id}", bookingId), user(A), null));

        // Recipient checks: shape, unknown, self; then a valid one shows only a short name.
        validate(A, bookingId, "SPZ12").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_SPACZ_ID"));
        validate(A, bookingId, "SPZ00U0001").andExpect(status().isUnprocessableEntity());
        validate(A, bookingId, "SPZ00D0004").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("RECIPIENT_NOT_FOUND"));
        validate(A, bookingId, "spz-00a-0001").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("CANNOT_TRANSFER_TO_SELF"));
        validate(A, bookingId, " spz 00b 0002 ").andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Priya S."))
                .andExpect(jsonPath("$.spaczId").value("SPZ00B0002"))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.phone").doesNotExist());
        // Only the holder can use their booking; vendors cannot use the student endpoints.
        validate(B, bookingId, "SPZ00C0003").andExpect(status().isNotFound());
        send(post("/api/bookings/{id}/transfer/validate-recipient", bookingId), vendor, "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isForbidden());

        // Request: PENDING, the booking is still A's; a second request is refused.
        JsonNode request = json(send(post("/api/bookings/{id}/transfer", bookingId), user(A), "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.recipientName").value("Priya S.")));
        long transferId = request.path("id").asLong();
        assertThat(request.path("transferReference").asText()).startsWith("TRF-");
        send(post("/api/bookings/{id}/transfer", bookingId), user(A), "{\"spaczId\":\"SPZ00C0003\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("TRANSFER_ALREADY_PENDING"));
        send(get("/api/bookings/{id}/transfer", bookingId), user(A), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.owner").value(true))
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.latestRequest.status").value("PENDING"));
        // While it waits: the recipient sees nothing, and A cannot cancel the booking itself.
        send(get("/api/bookings/{id}", bookingId), user(B), null).andExpect(status().isNotFound());
        send(get("/api/bookings/{id}/transfer", bookingId), user(B), null).andExpect(status().isNotFound());
        send(post("/api/bookings/{id}/cancel", bookingId), user(A), null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("TRANSFER_PENDING"));
        assertThat(only("TRANSFER_REQUESTED").recipientUserId()).isEqualTo(A);
        assertThat(only("TRANSFER_REQUEST_RECEIVED")).satisfies(n -> {
            assertThat(n.recipientUserId()).isEqualTo(vendorId);
            assertThat(n.body()).contains("Rahul Kumar", "Priya Sharma", "SPZ00B0002");
        });

        // The hall sees it; other vendors, students and the recipient cannot decide it.
        send(get("/api/vendors/me/transfers?status=PENDING"), vendor, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(transferId))
                .andExpect(jsonPath("$.content[0].currentOwner.name").value("Rahul Kumar"))
                .andExpect(jsonPath("$.content[0].currentOwner.spaczId").value("SPZ00A0001"))
                .andExpect(jsonPath("$.content[0].newOwner.name").value("Priya Sharma"))
                .andExpect(jsonPath("$.content[0].seatNumber").value(hall.seatNumbers.get(0)));
        send(get("/api/vendors/me/bookings?studyHallId=" + hall.id), vendor, null)
                .andExpect(jsonPath("$.content[0].transferPending").value(true))
                .andExpect(jsonPath("$.content[0].transferred").value(false));
        approvedVendorWithHall(95_102);
        send(post("/api/vendors/me/transfers/{id}/approve", transferId), TestTokens.bearer(95_102, "VENDOR"), null)
                .andExpect(status().isNotFound());
        send(get("/api/vendors/me/transfers/{id}", transferId), TestTokens.bearer(95_102, "VENDOR"), null)
                .andExpect(status().isNotFound());
        send(post("/api/vendors/me/transfers/{id}/approve", transferId), user(B), null).andExpect(status().isForbidden());
        send(post("/api/vendors/me/transfers/{id}/approve", transferId), user(A), null).andExpect(status().isForbidden());

        // Approve: same booking, new holder; nothing else changes.
        send(post("/api/vendors/me/transfers/{id}/approve", transferId), vendor, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.reviewedByRole").value("VENDOR"))
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty());
        send(post("/api/vendors/me/transfers/{id}/approve", transferId), vendor, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("TRANSFER_ALREADY_PROCESSED"));
        send(post("/api/vendors/me/transfers/{id}/reject", transferId), vendor, null).andExpect(status().isConflict());

        JsonNode after = json(send(get("/api/bookings/{id}", bookingId), user(B), null));
        assertThat(after.path("userId").asLong()).isEqualTo(B);
        for (String field : List.of("id", "bookingReference", "seatId", "seatNumber", "plan", "startDate", "endDate",
                "units", "unitPrice", "totalPrice", "baseAmount", "status", "confirmedAt")) {
            assertThat(after.path(field)).as(field).isEqualTo(before.path(field));
        }
        send(get("/api/bookings/{id}", bookingId), user(A), null).andExpect(status().isNotFound());
        send(post("/api/bookings/{id}/cancel", bookingId), user(A), null).andExpect(status().isNotFound());
        assertThat(json(send(get("/api/bookings/me"), user(B), null)).path("content").findValuesAsText("id"))
                .contains(String.valueOf(bookingId));
        assertThat(json(send(get("/api/bookings/me"), user(A), null)).path("content").findValuesAsText("id"))
                .doesNotContain(String.valueOf(bookingId));
        send(get("/api/bookings/{id}/transfer", bookingId), user(B), null)
                .andExpect(jsonPath("$.owner").value(true))
                .andExpect(jsonPath("$.receivedFrom.displayName").value("Rahul K."));
        send(get("/api/bookings/{id}/transfer", bookingId), user(A), null)
                .andExpect(jsonPath("$.owner").value(false))
                .andExpect(jsonPath("$.latestRequest.status").value("APPROVED"));
        send(get("/api/bookings/transfers/me"), user(A), null)
                .andExpect(jsonPath("$.content[0].id").value(transferId))
                .andExpect(jsonPath("$.content[0].status").value("APPROVED"));
        // Only one booking for the seat, and it is B's: no second allocation.
        send(get("/api/vendors/me/bookings?studyHallId=" + hall.id), vendor, null)
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].booking.userId").value(B))
                .andExpect(jsonPath("$.content[0].transferred").value(true))
                .andExpect(jsonPath("$.content[0].transferPending").value(false))
                .andExpect(jsonPath("$.content[0].ownershipChain[0].from.spaczId").value("SPZ00A0001"))
                .andExpect(jsonPath("$.content[0].ownershipChain[0].to.spaczId").value("SPZ00B0002"));
        // Hall memberships moved with it.
        JsonNode students = json(send(get("/api/vendors/me/students?studyHallId=" + hall.id), vendor, null)).path("content");
        assertThat(statusOf(students, A)).isEqualTo("CANCELLED");
        assertThat(statusOf(students, B)).isEqualTo("ACTIVE");
        assertThat(only("TRANSFER_APPROVED").recipientUserId()).isEqualTo(A);
        assertThat(only("MEMBERSHIP_TRANSFERRED_IN")).satisfies(n -> {
            assertThat(n.recipientUserId()).isEqualTo(B);
            assertThat(n.data()).containsEntry("bookingId", String.valueOf(bookingId));
        });
        // The status timeline records the change of holder.
        JsonNode timeline = json(send(get("/api/bookings/{id}/history", bookingId), vendor, null)).path("statusHistory");
        assertThat(timeline.findValuesAsText("reason")).anyMatch(r -> r.contains("Membership transferred")
                && r.contains("SPZ00A0001") && r.contains("SPZ00B0002"));

        // B transfers it on to C: the chain keeps every owner.
        long second = id(send(post("/api/bookings/{id}/transfer", bookingId), user(B), "{\"spaczId\":\"SPZ00C0003\"}")
                .andExpect(status().isCreated()), "id");
        send(post("/api/vendors/me/transfers/{id}/approve", second), vendor, null).andExpect(status().isOk());
        send(get("/api/vendors/me/bookings/{id}/transfers", bookingId), vendor, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.transferred").value(true))
                .andExpect(jsonPath("$.ownershipChain.length()").value(2))
                .andExpect(jsonPath("$.ownershipChain[0].from.name").value("Rahul Kumar"))
                .andExpect(jsonPath("$.ownershipChain[1].from.name").value("Priya Sharma"))
                .andExpect(jsonPath("$.ownershipChain[1].to.name").value("Arjun Rao"))
                .andExpect(jsonPath("$.requests.length()").value(2));
        send(get("/api/vendors/me/bookings/{id}/transfers", bookingId), TestTokens.bearer(95_102, "VENDOR"), null)
                .andExpect(status().isNotFound());
        send(get("/api/bookings/{id}", bookingId), user(B), null).andExpect(status().isNotFound());
        send(get("/api/bookings/{id}", bookingId), user(C), null).andExpect(status().isOk());
    }

    @Test
    void requestsCanBeCancelledOrRejectedAndTheBookingStays() throws Exception {
        long vendorId = 95_111;
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        Hall hall = liveHall(vendorId, "Transfer Hall Gachibowli");
        LocalDate start = today().plusDays(3);
        long bookingId = confirmedBooking(A, hall, hall.seats.get(0), start, start.plusDays(4));

        // Cancel by the student; then it cannot be cancelled again or decided.
        long first = id(send(post("/api/bookings/{id}/transfer", bookingId), user(A), "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isCreated()), "id");
        send(post("/api/bookings/transfers/{id}/cancel", first), user(B), null).andExpect(status().isNotFound());
        send(post("/api/bookings/transfers/{id}/cancel", first), user(A), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        send(post("/api/bookings/transfers/{id}/cancel", first), user(A), null).andExpect(status().isConflict());
        send(post("/api/vendors/me/transfers/{id}/approve", first), vendor, null).andExpect(status().isConflict());
        assertThat(byType("TRANSFER_CANCELLED")).isNotEmpty();

        // A new request is allowed again; the hall rejects it with a reason the student can read.
        long second = id(send(post("/api/bookings/{id}/transfer", bookingId), user(A), "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isCreated()), "id");
        send(post("/api/vendors/me/transfers/{id}/reject", second), vendor, "{\"reason\":\"Please visit the desk with the recipient\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        send(get("/api/bookings/{id}/transfer", bookingId), user(A), null)
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.latestRequest.status").value("REJECTED"))
                .andExpect(jsonPath("$.latestRequest.rejectionReason").value("Please visit the desk with the recipient"));
        send(get("/api/bookings/{id}", bookingId), user(A), null).andExpect(jsonPath("$.userId").value(A));
        assertThat(byType("TRANSFER_REJECTED")).anySatisfy(n -> assertThat(n.body()).contains("Please visit the desk"));
        send(get("/api/vendors/me/transfers?status=REJECTED"), vendor, null)
                .andExpect(jsonPath("$.content[0].id").value(second));
        send(get("/api/vendors/me/transfers?status=CANCELLED"), vendor, null)
                .andExpect(jsonPath("$.content[0].id").value(first));
    }

    @Test
    void onlyConfirmedCurrentBookingsToEligibleRecipientsCanBeTransferred() throws Exception {
        long vendorId = 95_121;
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        Hall hall = liveHall(vendorId, "Transfer Hall Kondapur");
        LocalDate start = today().plusDays(4);

        // Unpaid hold.
        long held = id(send(post("/api/bookings"), user(A), bookingBody(hall, hall.seats.get(0), start, start))
                .andExpect(status().isCreated()), "id");
        validate(A, held, "SPZ00B0002").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("TRANSFER_NOT_ELIGIBLE"));
        // Cancelled booking.
        send(post("/api/bookings/{id}/cancel", held), user(A), null).andExpect(status().isOk());
        send(post("/api/bookings/{id}/transfer", held), user(A), "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("TRANSFER_NOT_ELIGIBLE"));

        // Recipient already has a booking at this hall for those dates.
        long mine = confirmedBooking(A, hall, hall.seats.get(1), start, start.plusDays(2));
        long theirs = confirmedBooking(B, hall, hall.seats.get(2), start.plusDays(1), start.plusDays(1));
        validate(A, mine, "SPZ00B0002").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RECIPIENT_HAS_BOOKING"));

        // The recipient becomes ineligible between request and approval: approval is refused and nothing changes.
        long requested = id(send(post("/api/bookings/{id}/transfer", mine), user(A), "{\"spaczId\":\"SPZ00C0003\"}")
                .andExpect(status().isCreated()), "id");
        confirmedBooking(C, hall, hall.seats.get(3), start, start);
        send(post("/api/vendors/me/transfers/{id}/approve", requested), vendor, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("RECIPIENT_NOT_ELIGIBLE"));
        send(get("/api/bookings/{id}", mine), user(A), null).andExpect(jsonPath("$.userId").value(A));
        send(get("/api/vendors/me/transfers/{id}", requested), vendor, null).andExpect(jsonPath("$.status").value("PENDING"));
        // The hall can still reject it.
        send(post("/api/vendors/me/transfers/{id}/reject", requested), vendor, null).andExpect(status().isOk());
        assertThat(theirs).isPositive();
    }

    @Test
    void aFailedApprovalRollsBackEverything() throws Exception {
        long vendorId = 95_131;
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        Hall hall = liveHall(vendorId, "Transfer Hall Miyapur");
        LocalDate start = today().plusDays(2);
        long bookingId = confirmedBooking(A, hall, hall.seats.get(0), start, start.plusDays(5));
        long transferId = id(send(post("/api/bookings/{id}/transfer", bookingId), user(A), "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isCreated()), "id");

        // Fails after the booking's holder was already changed in the transaction.
        doThrow(new IllegalStateException("simulated failure")).when(enrollmentService).recordTransferredBooking(any(), any());
        try {
            send(post("/api/vendors/me/transfers/{id}/approve", transferId), vendor, null)
                    .andExpect(status().is5xxServerError());
        } finally {
            reset(enrollmentService);
        }
        send(get("/api/bookings/{id}", bookingId), user(A), null).andExpect(jsonPath("$.userId").value(A));
        send(get("/api/bookings/{id}", bookingId), user(B), null).andExpect(status().isNotFound());
        send(get("/api/vendors/me/transfers/{id}", transferId), vendor, null)
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.reviewedAt").doesNotExist());
        assertThat(byType("TRANSFER_APPROVED")).isEmpty();

        // Retrying works once the failure is gone.
        send(post("/api/vendors/me/transfers/{id}/approve", transferId), vendor, null).andExpect(status().isOk());
        send(get("/api/bookings/{id}", bookingId), user(B), null).andExpect(jsonPath("$.userId").value(B));
    }

    @Test
    void concurrentApprovalsMoveTheBookingOnce() throws Exception {
        long vendorId = 95_141;
        Hall hall = liveHall(vendorId, "Transfer Hall Ameerpet");
        LocalDate start = today().plusDays(2);
        long bookingId = confirmedBooking(A, hall, hall.seats.get(0), start, start.plusDays(3));
        long transferId = id(send(post("/api/bookings/{id}/transfer", bookingId), user(A), "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isCreated()), "id");

        AuthenticatedUser owner = new AuthenticatedUser(vendorId, "owner@test.local", Role.VENDOR);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                Callable<Boolean> approve = () -> {
                    go.await();
                    try {
                        transferService.approve(owner, transferId);
                        return true;
                    } catch (RuntimeException ex) {
                        return false;
                    }
                };
                results.add(pool.submit(approve));
            }
            go.countDown();
            int successes = 0;
            for (Future<Boolean> result : results) {
                successes += result.get() ? 1 : 0;
            }
            assertThat(successes).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        send(get("/api/bookings/{id}", bookingId), user(B), null).andExpect(jsonPath("$.userId").value(B));
        send(get("/api/vendors/me/bookings/{id}/transfers", bookingId), TestTokens.bearer(vendorId, "VENDOR"), null)
                .andExpect(jsonPath("$.ownershipChain.length()").value(1));
    }

    @Test
    void aPaidBookingMovesWithoutTouchingItsPaymentsAndTheNewHolderSeesNoneOfThem() throws Exception {
        long vendorId = 95_151;
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        Hall hall = liveHall(vendorId, "Transfer Hall Kukatpally");
        LocalDate start = today().plusDays(2);
        long bookingId = id(send(post("/api/bookings"), user(A), bookingBody(hall, hall.seats.get(0), start, start.plusDays(6)))
                .andExpect(status().isCreated()), "id");
        // Paid at the hall: verified with the student's code, then confirmed by the vendor.
        JsonNode payment = json(send(post("/api/payments").header("Idempotency-Key", "trf-" + bookingId), user(A),
                "{\"bookingId\":" + bookingId + ",\"paymentMethod\":\"PAY_AT_HALL\"}").andExpect(status().isCreated()));
        long paymentId = payment.path("paymentId").asLong();
        send(post("/api/payments/pay-at-hall/verify-code"), vendor,
                "{\"paymentId\":" + paymentId + ",\"code\":\"" + payment.path("verificationCode").asText() + "\"}")
                .andExpect(status().isOk());
        send(post("/api/payments/pay-at-hall/{id}/confirm", paymentId), vendor, null).andExpect(status().isOk());
        String paymentsBefore = jdbc.queryForList("select id, user_id, booking_id, status, final_amount from payments "
                + "where booking_id = ? order by id", bookingId).toString();
        String ledgerBefore = jdbc.queryForList("select id, user_id, booking_id, type, status, amount from payment_transactions "
                + "where booking_id = ? order by id", bookingId).toString();
        assertThat(ledgerBefore).contains("PAYMENT");

        long transferId = id(send(post("/api/bookings/{id}/transfer", bookingId), user(A), "{\"spaczId\":\"SPZ00B0002\"}")
                .andExpect(status().isCreated()), "id");
        send(post("/api/vendors/me/transfers/{id}/approve", transferId), vendor, null).andExpect(status().isOk());

        // No new payment, charge or refund; the payer stays the payer.
        assertThat(jdbc.queryForList("select id, user_id, booking_id, status, final_amount from payments "
                + "where booking_id = ? order by id", bookingId).toString()).isEqualTo(paymentsBefore);
        assertThat(jdbc.queryForList("select id, user_id, booking_id, type, status, amount from payment_transactions "
                + "where booking_id = ? order by id", bookingId).toString()).isEqualTo(ledgerBefore);
        // The new holder's timeline shows the booking's history but none of the previous holder's money.
        JsonNode mine = json(send(get("/api/bookings/{id}/history", bookingId), user(B), null));
        assertThat(mine.path("payments")).isEmpty();
        assertThat(mine.path("transactions")).isEmpty();
        assertThat(mine.path("statusHistory")).isNotEmpty();
        // The hall still sees the full record.
        JsonNode hallView = json(send(get("/api/bookings/{id}/history", bookingId), vendor, null));
        assertThat(hallView.path("payments")).hasSize(1);
        assertThat(hallView.path("transactions")).hasSize(1);
        // The payer keeps their own payment.
        send(get("/api/payments/{id}", paymentId), user(A), null).andExpect(status().isOk());
        send(get("/api/payments/{id}", paymentId), user(B), null).andExpect(status().is4xxClientError());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private record Hall(long id, List<Long> seats, List<String> seatNumbers) {
    }

    private Hall liveHall(long vendorId, String name) throws Exception {
        String vendor = TestTokens.bearer(vendorId, "VENDOR");
        registeredVendor(vendorId);
        send(put("/api/vendors/me"), vendor, """
                {"businessName":"%s","contactName":"Owner","phone":"+919812345000",
                 "addressLine":"Road 2","city":"Hyderabad"}""".formatted(name)).andExpect(status().isOk());
        long hallId = id(send(post("/api/studyhalls"), vendor, """
                {"name":"%s","addressLine":"Road 2","city":"Hyderabad","state":"Telangana",
                 "pricePerDay":100.00,"openingTime":"06:00","closingTime":"22:00"}""".formatted(name))
                .andExpect(status().isCreated()), "id");
        JsonNode block = json(send(post("/api/studyhalls/{id}/blocks", hallId), vendor,
                "{\"name\":\"Main\",\"totalRows\":1,\"totalColumns\":4,\"dailyPrice\":100.00}").andExpect(status().isCreated()));
        send(post("/api/vendors/me/submit"), vendor, null).andExpect(status().isOk());
        send(post("/api/studyhalls/{id}/submit", hallId), vendor, null).andExpect(status().isOk());
        internal(patch("/internal/studyhalls/{id}/status", hallId), "{\"action\":\"APPROVE\"}").andExpect(status().isOk());
        internal(patch("/internal/vendors/{id}/status", vendorId), "{\"action\":\"APPROVE\"}").andExpect(status().isOk());
        List<Long> seats = new ArrayList<>();
        List<String> numbers = new ArrayList<>();
        block.path("seats").forEach(s -> {
            seats.add(s.path("id").asLong());
            numbers.add(s.path("seatNumber").asText());
        });
        return new Hall(hallId, seats, numbers);
    }

    private void approvedVendorWithHall(long vendorId) throws Exception {
        liveHall(vendorId, "Other Vendor Hall " + vendorId);
    }

    private long confirmedBooking(long student, Hall hall, long seatId, LocalDate start, LocalDate end) throws Exception {
        long bookingId = id(send(post("/api/bookings"), user(student), bookingBody(hall, seatId, start, end))
                .andExpect(status().isCreated()), "id");
        send(post("/api/bookings/{id}/confirm", bookingId), ADMIN, null).andExpect(status().isOk());
        return bookingId;
    }

    private static String bookingBody(Hall hall, long seatId, LocalDate start, LocalDate end) {
        return "{\"studyHallId\":" + hall.id + ",\"seatId\":" + seatId + ",\"startDate\":\"" + start
                + "\",\"endDate\":\"" + end + "\"}";
    }

    private org.springframework.test.web.servlet.ResultActions validate(long student, long bookingId, String spaczId)
            throws Exception {
        return send(post("/api/bookings/{id}/transfer/validate-recipient", bookingId), user(student),
                "{\"spaczId\":\"" + spaczId + "\"}");
    }

    private static String statusOf(JsonNode enrollments, long userId) {
        for (JsonNode e : enrollments) {
            if (e.path("student").path("userId").asLong() == userId) {
                return e.path("status").asText();
            }
        }
        return null;
    }

    private static String user(long id) {
        return TestTokens.bearer(id, "USER");
    }

    private static LocalDate today() {
        return LocalDate.now(IST);
    }

    private List<NotificationEvent> byType(String type) {
        return events.stream(NotificationEvent.class).filter(n -> n.type().equals(type)).toList();
    }

    private NotificationEvent only(String type) {
        List<NotificationEvent> matches = byType(type);
        assertThat(matches).as("notifications of type %s", type).hasSize(1);
        return matches.get(0);
    }
}
