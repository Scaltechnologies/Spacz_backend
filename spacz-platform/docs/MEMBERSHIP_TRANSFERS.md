# Seat membership transfers

A student hands a **confirmed booking** (seat membership) to another registered SPACZ user, identified by their
SPACZ ID. The hall (owner, or an incharge whose halls/floors cover the seat) accepts or rejects the request.
Nothing changes until the hall accepts.

On acceptance **only the holder changes** (`bookings.user_id`). These stay the same:

- the booking ID and reference;
- the seat, plan and dates;
- the prices and offer;
- payments and ledger rows.

No payment is created and nothing is refunded. The previous holder loses access, and the recipient sees the booking in
`GET /api/bookings/me`.

Owned by **studyhall-service**, which owns bookings. The recipient lookup goes to **user-service**, which owns SPACZ IDs.
All public routes sit under the existing gateway prefixes (`/api/bookings/**` and `/api/vendors/**`), so no gateway
or nginx change is needed.

## Rules

| Check | When | Error |
|---|---|---|
| Booking belongs to the caller (from the JWT) | validate / request | 404 |
| Booking is CONFIRMED and has not ended | validate / request / approve | 422 / 409 `TRANSFER_NOT_ELIGIBLE` |
| SPACZ ID well formed | validate / request | 422 `INVALID_SPACZ_ID` |
| Recipient is a live SPACZ account (deleted accounts excluded) | validate / request / approve | 404 `RECIPIENT_NOT_FOUND`, 409 `RECIPIENT_NOT_ELIGIBLE` |
| Recipient is not the holder | validate / request | 422 `CANNOT_TRANSFER_TO_SELF` |
| Recipient has no booking or live hold in the same hall on overlapping dates | validate / request / approve | 409 `RECIPIENT_HAS_BOOKING` / `RECIPIENT_NOT_ELIGIBLE` |
| At most one PENDING request per booking | request | 409 `TRANSFER_ALREADY_PENDING` |
| The booking cannot be cancelled while a request is PENDING | `POST /api/bookings/{id}/cancel` | 409 `TRANSFER_PENDING` |
| Holder unchanged since the request | approve | 409 `TRANSFER_OWNER_CHANGED` |
| Only PENDING requests can be cancelled, approved or rejected | cancel / approve / reject | 409 `TRANSFER_ALREADY_PROCESSED` |
| Hall owned by the caller (incharges: seat within their reach) | all vendor routes | 404 |
| Suspended vendors cannot decide | approve / reject | 403 `VENDOR_SUSPENDED` |

**Concurrency.** Every path that creates or decides a request row-locks the booking first and then the request
(`SELECT … FOR UPDATE`, always in that order), and re-reads both under the lock. Two more safeguards back this up:

- a partial unique index (`uq_booking_transfers_one_pending`);
- the booking's `@Version`.

**Atomicity.** Approval runs as one transaction: holder change, enrollment hand-over, request status, and the
booking-history row. Any failure rolls all of it back.

**Enrollments.** The recipient gets (or extends) a membership of the hall. The previous holder's booking-made
membership ends (`CANCELLED`) unless another of their confirmed bookings in the hall keeps it going. Walk-in
memberships that the hall added by hand are never touched.

**Privacy.**

- Students see only a short recipient name ("Priya S.") and SPACZ ID, never contact details.
- `GET /api/bookings/{id}/history` shows a student only their own payments and ledger rows. The new holder never
  sees the previous holder's payments.
- The hall sees full names and SPACZ IDs.

## Database: `V23__booking_transfers.sql`

The migration adds the `booking_transfers` table. It is append-only: rows are never deleted.

| Column(s) | Meaning |
|---|---|
| `transfer_reference` | `TRF-XXXXXXXXXX`, unique |
| `booking_id` | FK to `bookings` |
| `study_hall_id` | FK to `study_halls` |
| `seat_id` | FK to `seats` |
| `vendor_id` | The hall owner's account |
| `original_user_id`, `original_name`, `original_display_name`, `original_spacz_id` | Snapshot of the holder at request time |
| `recipient_user_id`, `recipient_name`, `recipient_display_name`, `recipient_spacz_id` | Snapshot of the recipient at request time |
| `status` | `PENDING`, `APPROVED`, `REJECTED` or `CANCELLED` |
| `requested_at`, `reviewed_at`, `cancelled_at` | When the request was made, decided or withdrawn |
| `reviewed_by_id`, `reviewed_by_role`, `reviewed_by_name` | Who decided it: `VENDOR`, or `INCHARGE` with the incharge's own account |
| `rejection_reason` | Optional, shown to the student |
| `created_at`, `updated_at`, `version` | Audit and optimistic-locking columns |

**Checks:**

- valid status;
- the two parties differ;
- valid reviewer role;
- `reviewed_at` is set once the request is decided.

**Indexes:**

- the one-PENDING-per-booking partial unique index;
- by booking, by vendor + status, by original user, and by recipient.

The APPROVED rows of a booking, ordered by `reviewed_at`, are its **ownership chain** (A → B → C …). On approval,
studyhall-service also appends a `booking_status_history` row (`CONFIRMED → CONFIRMED`). Its reason reads
"Membership transferred (TRF-…) from … to …; approved by …".

`bookings` itself is unchanged. `user_id` was already updatable in the database; only the JPA mapping changed.

## APIs

### Students (role USER), studyhall-service

| Method & path | Purpose |
|---|---|
| `GET /api/bookings/{id}/transfer` | Transfer state of the booking (fields below) |
| `POST /api/bookings/{id}/transfer/validate-recipient` | Body `{ "spaczId": "SPZ4K7QX2M" }`; returns `{ spaczId, displayName }`. Creates nothing |
| `POST /api/bookings/{id}/transfer` | Same body; **201** with the PENDING request |
| `GET /api/bookings/transfers/me` | Requests I made, newest first (paged) |
| `POST /api/bookings/transfers/{transferId}/cancel` | Withdraw my PENDING request |

`GET /api/bookings/{id}/transfer` returns:

| Field | Meaning |
|---|---|
| `owner` | `false` when the caller transferred the booking away; they then see only their own request |
| `eligible`, `ineligibleReason` | Whether it can be transferred now, and why not |
| `latestRequest` | The caller's latest request on this booking |
| `receivedFrom` | Who transferred it to the caller, when it reached them that way |

The recipient gets a 404 until the transfer is approved.

### Hall (roles VENDOR, INCHARGE), studyhall-service

| Method & path | Purpose |
|---|---|
| `GET /api/vendors/me/transfers?status=&studyHallId=` | Requests at my halls (paged, newest first) |
| `GET /api/vendors/me/transfers/{transferId}` | One request, with `currentOwner`, `newOwner`, membership and request details |
| `POST /api/vendors/me/transfers/{transferId}/approve` | Accept. The booking moves to the recipient |
| `POST /api/vendors/me/transfers/{transferId}/reject` | Body `{ "reason": "…" }` (optional). Reject |
| `GET /api/vendors/me/bookings/{bookingId}/transfers` | `ownershipChain` (oldest first) and every request on the booking |

`GET /api/vendors/me/bookings` items gained three fields; the change is additive:

- `transferred`
- `transferPending`
- `ownershipChain`: `chain[0].from` is the original customer.

### Internal, user-service

| Method & path | Purpose |
|---|---|
| `GET /internal/users/by-spacz-id?spaczId=` | A live student by SPACZ ID, for studyhall-service. Needs the internal API key. 422 `INVALID_SPACZ_ID`, 404 when unknown or deleted |

## Notifications

Sent through the existing notification-service pipeline, after commit only:

| Type | To | Delivery |
|---|---|---|
| `TRANSFER_REQUESTED` | holder | in-app |
| `TRANSFER_REQUEST_RECEIVED` | hall owner | push; `screen=vendor-transfer` |
| `TRANSFER_APPROVED` | previous holder | push |
| `MEMBERSHIP_TRANSFERRED_IN` | recipient | push; `entityType=BOOKING` |
| `TRANSFER_REJECTED` | holder | push; includes the reason |
| `TRANSFER_CANCELLED` | holder | in-app |
| `TRANSFER_REQUEST_WITHDRAWN` | hall owner | in-app |

Notifications go to the hall **owner's** account. Incharges see requests in the app's list but have no personal
notification, which matches how booking notifications already work.

## Tests

The tests run on H2. Docker is not needed.

```bash
cd spacz-platform
./mvnw -pl spacz-studyhall-service test -Dtest=MembershipTransferApiTest
./mvnw -pl spacz-user-service test -Dtest=SpaczIdPhotoAndReviewApiTest
./mvnw -pl spacz-studyhall-service,spacz-user-service test   # full suites
```

`MembershipTransferApiTest` covers:

- recipient validation (malformed, unknown, self, clashing booking);
- request, duplicate request, cancel and reject (reason visible to the student);
- approve: same booking ID, seat, dates and prices; old holder gets 404, new holder 200;
- enrollments moved, notifications sent;
- other vendors and students get 404/403;
- the recipient cannot see the booking before approval;
- the booking cannot be cancelled while a request is pending;
- B → C repeat transfer and the full chain;
- approval refused when the recipient becomes ineligible;
- rollback of a failed approval;
- 4 concurrent approvals → exactly one succeeds;
- a paid (pay-at-hall) booking: payments and ledger byte-identical after the transfer, and hidden from the new holder.
