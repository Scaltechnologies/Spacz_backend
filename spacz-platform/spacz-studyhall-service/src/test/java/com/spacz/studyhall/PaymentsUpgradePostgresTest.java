package com.spacz.studyhall;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V24-V28 on a database that already has bookings being paid for and system refunds waiting. */
@Testcontainers(disabledWithoutDocker = true)
class PaymentsUpgradePostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),
            POSTGRES.getUsername(), POSTGRES.getPassword()));

    @Test
    void existingHoldsPaymentsLedgerAndWalletKeepTheirDataAndGetRefundRecords() {
        Flyway.configure().dataSource(db.getDataSource()).target(MigrationVersion.fromVersion("23")).load().migrate();
        long vendor = insert("insert into vendor_profiles (vendor_id, business_name, status) values (9, 'V', 'APPROVED')");
        long hall = insert("insert into study_halls (vendor_profile_id, name, city, state, price_per_day, status) values (" + vendor
                + ", 'H', 'C', 'S', 100, 'ACTIVE')");
        long floor = insert("insert into floors (study_hall_id, name, floor_number) values (" + hall + ", 'G', 0)");
        long block = insert("insert into blocks (study_hall_id, floor_id, name, total_rows, total_columns) values (" + hall + "," + floor + ", 'B', 1, 7)");
        long[] seats = new long[7];
        for (int i = 0; i < 7; i++) {
            seats[i] = insert("insert into seats (study_hall_id, block_id, seat_number, row_index, column_index, seat_type, status) values ("
                    + hall + "," + block + ",'S" + i + "', 1," + (i + 1) + ", 'STANDARD', 'AVAILABLE')");
        }
        long checkout = booking("B0", hall, seats[0], "PENDING", null);
        long online = booking("B1", hall, seats[1], "PENDING", "GRP-1");
        long mate = booking("B2", hall, seats[2], "PENDING", "GRP-1");
        long atHall = booking("B3", hall, seats[3], "PENDING", null);
        long lost = booking("B4", hall, seats[4], "EXPIRED", null);
        long returned = booking("B5", hall, seats[5], "CANCELLED", null);
        long abandoned = booking("B6", hall, seats[6], "PENDING", null);
        payment(abandoned, hall, seats[6], "CANCELLED", "ONLINE");
        payment(online, hall, seats[1], "PROCESSING", "ONLINE");
        payment(atHall, hall, seats[3], "PENDING", "PAY_AT_HALL");
        long owed = payment(lost, hall, seats[4], "REFUND_PENDING", "ONLINE");
        long done = payment(returned, hall, seats[5], "REFUNDED", "ONLINE");
        db.update("insert into payment_attempts (payment_id, attempt_number, gateway_provider, gateway_order_id, gateway_payment_id, status) "
                + "values (?, 1, 'RAZORPAY', 'order_1', 'pay_1', 'SUCCESS')", owed);
        for (long p : new long[]{owed, done}) {
            for (String type : new String[]{"PAYMENT", "REFUND"}) {
                db.update("insert into payment_transactions (transaction_reference, type, status, payment_id, booking_id, booking_reference, "
                        + "user_id, vendor_id, study_hall_id, payment_method, amount, occurred_at) values (?, ?, ?, ?, ?, 'B', 7, 9, ?, 'ONLINE', 100, now())",
                        "TXN-" + p + type, type, type.equals("REFUND") && p == owed ? "PENDING" : "SUCCESS", p, p == owed ? lost : returned, hall);
            }
        }
        long before = db.queryForObject("select count(*) from payment_transactions", Long.class);

        Flyway.configure().dataSource(db.getDataSource()).load().migrate();

        assertThat(holdType(checkout)).isEqualTo("CHECKOUT");
        assertThat(holdType(online)).isEqualTo("ONLINE_PAYMENT");
        assertThat(holdType(mate)).as("the other seat of the group").isEqualTo("ONLINE_PAYMENT");
        assertThat(holdType(atHall)).isEqualTo("PAY_AT_HALL");
        assertThat(db.queryForList("select id from bookings where payment_check_pending", Long.class))
                .as("only a hold whose online payment ended without success").containsExactly(abandoned);
        assertThat(db.queryForMap("select status, source, gateway_payment_id, next_check_at is not null as due from payment_refunds where payment_id = ?", owed))
                .containsEntry("status", "PENDING").containsEntry("source", "SYSTEM").containsEntry("gateway_payment_id", "pay_1").containsEntry("due", true);
        assertThat(db.queryForMap("select status, next_check_at is not null as due from payment_refunds where payment_id = ?", done))
                .containsEntry("status", "SUCCESSFUL").containsEntry("due", false);
        assertThat(db.queryForObject("select refunded_amount from payments where id = ?", BigDecimal.class, done)).isEqualByComparingTo("100");
        assertThat(db.queryForObject("select refunded_amount from payments where id = ?", BigDecimal.class, owed)).isEqualByComparingTo("0");
        assertThat(db.queryForObject("select count(*) from payment_transactions", Long.class)).isEqualTo(before);
        assertThat(db.queryForObject("select count(*) from payment_transactions where type = 'REFUND' and refund_id is null", Long.class)).isZero();

        // Rules start as they were before, and no offer on an existing booking counts as combinable.
        assertThat(db.queryForMap("select student_cancellation_enabled, cancel_min_notice_hours, refund_requests_enabled, refund_min_notice_hours, "
                + "refund_request_window_days, created_by from cancellation_policies")).containsEntry("student_cancellation_enabled", true)
                .containsEntry("cancel_min_notice_hours", 0).containsEntry("refund_requests_enabled", true).containsEntry("refund_min_notice_hours", 0)
                .containsEntry("refund_request_window_days", null).containsEntry("created_by", null);
        assertThat(db.queryForObject("select count(*) from bookings where alternate_offer_id is not null or alternate_offer_discount <> 0", Long.class)).isZero();

        // The database itself refuses a second payment row, a second refund of a booking, and more than was paid.
        assertThatThrownBy(() -> db.update("insert into payment_transactions (transaction_reference, type, status, payment_id, booking_id, booking_reference, "
                + "user_id, vendor_id, study_hall_id, payment_method, amount, occurred_at) select 'TXN-DUP', type, status, payment_id, booking_id, "
                + "booking_reference, user_id, vendor_id, study_hall_id, payment_method, amount, now() from payment_transactions where type = 'PAYMENT' limit 1"))
                .isInstanceOf(DataIntegrityViolationException.class);
        String refund = "insert into payment_refunds (refund_reference, payment_id, booking_id, booking_reference, user_id, vendor_id, study_hall_id, "
                + "source, status, paid_amount, max_amount, amount, requested_at) values (?, ?, ?, 'B', 7, 9, ?, 'ADMIN', 'PENDING', 100, 100, ?, now())";
        assertThatThrownBy(() -> db.update(refund, "RFD-1", owed, lost, hall, 10)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> db.update(refund, "RFD-2", owed, returned, hall, 101)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> db.update("update payments set refunded_amount = 101 where id = ?", owed)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private long booking(String ref, long hall, long seat, String status, String group) {
        return insert("insert into bookings (booking_reference, user_id, study_hall_id, seat_id, start_date, end_date, status, plan, unit_price, "
                + "total_price, base_amount, group_reference, hold_expires_at) values ('" + ref + "', 7, " + hall + "," + seat
                + ", date '2027-03-01', date '2027-03-01', '" + status + "', 'DAILY', 100, 100, 100, "
                + (group == null ? "null" : "'" + group + "'") + ", now())");
    }

    private long payment(long booking, long hall, long seat, String status, String method) {
        return insert("insert into payments (user_id, booking_id, study_hall_id, seat_id, vendor_id, booking_reference, description, final_amount, "
                + "status, payment_method, expires_at, refunded_at) values (7," + booking + "," + hall + "," + seat + ", 9, 'B', 'x', 100, '" + status + "', '"
                + method + "', now(), " + (status.equals("REFUNDED") ? "now()" : "null") + ")");
    }

    private String holdType(long booking) {
        return db.queryForObject("select hold_type from bookings where id = ?", String.class, booking);
    }

    private long insert(String sql) {
        return db.queryForObject(sql + " returning id", Long.class);
    }
}
