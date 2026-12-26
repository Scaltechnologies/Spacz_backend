# Coupons and refunds

Both live in studyhall-service (`com.spacz.studyhall.coupon`, `com.spacz.studyhall.refund`) next to the bookings
and payments they change, so each change commits in one transaction. admin-service passes admin calls through and
writes the audit log. Tables: Flyway `V24` (hold types), `V25` (coupons), `V26` (refunds),
`V27` (cancellation and refund rules, offers and coupons together), `V28` (ask Razorpay before a held seat is released); admin-service `V8` (which offers allow coupons).

## Coupons

### Rules

* The server computes every amount. A client sends only the code.
* A coupon and an automatic offer are combined only if an admin allowed it for that offer (`couponStackingAllowed`, off
  for every offer until then). If allowed, the coupon is taken from the price after the offer. If not, the coupon takes
  the offer's place (`replacedOfferTitle` in quotes and bookings), and a coupon that saves no more than the offer is
  refused with `COUPON_NOT_COMBINABLE`. Removing the coupon brings the offer back at the price first shown.
* The minimum booking amount is compared with
  the price before discounts. At least Rs. 1 always remains payable.
* `PERCENTAGE` may have a `maxDiscount`. A coupon can be limited to a plan and to chosen halls.
* A group booking counts as one use; the discount is divided over its seats.

### Lifecycle of one use

```
booking created or coupon applied ──► RESERVED ──booking confirmed──► REDEEMED
                                          └── removed / hold expired / cancelled unpaid ──► RELEASED
```

* Opening checkout uses nothing. `RESERVED` holds one use while the booking can still be paid, and a failed
  payment that can be retried keeps it.
* Limits are checked under a lock on the coupon row, so simultaneous bookings cannot exceed them.
* `REDEEMED` happens once per booking (unique constraint). It is **not** given back after a refund.
* If money arrives after the use was released, the limits are checked again; if none is left the payment is
  refunded in full.

### API

| Method & path | Who | Notes |
|---|---|---|
| `GET /api/coupons/available?studyHallId&plan&amount` | USER | with `eligible`, `ineligibleReason`, `estimatedDiscount` |
| `couponCode` in `POST /api/bookings`, `/quote`, `/group`, `/group/quote` | USER | optional |
| `PUT /api/bookings/{id}/coupon {code}` · `DELETE` | USER (owner) | on a booking not paid yet; returns the new prices |
| `GET /api/vendors/me/coupons?studyHallId` · `/{id}` · `/redemptions?couponId&studyHallId` | VENDOR | read only, own halls only |
| `GET /api/admin/coupons?q&state&studyHallId` · `/{id}` · `/redemptions?couponId&userId&status` | ADMIN | `state`: ACTIVE, SCHEDULED, EXPIRED, EXHAUSTED, INACTIVE, ARCHIVED |
| `PATCH /api/admin/offers/{id}/coupon-stacking {allowed}` | ADMIN | also `couponStackingAllowed` in `POST` / `PUT /api/admin/offers`; left out of a `PUT` it stays as it is |
| `POST /api/admin/coupons` · `PUT /{id}` · `PATCH /{id}/active {active}` · `DELETE /{id}` | ADMIN | delete archives; history is kept |

422: `COUPON_INVALID`, `COUPON_EXPIRED`, `COUPON_INACTIVE`, `COUPON_NOT_STARTED`, `COUPON_MIN_AMOUNT`,
`COUPON_USAGE_LIMIT_REACHED`, `COUPON_USER_LIMIT_REACHED`, `COUPON_ALREADY_USED`, `COUPON_HALL_NOT_ELIGIBLE`,
`COUPON_PLAN_NOT_ELIGIBLE`, `COUPON_NOT_APPLICABLE`, `COUPON_NOT_COMBINABLE`. 409: `COUPON_CODE_EXISTS`, `COUPON_CODE_LOCKED` (already used,
so the code cannot change), `COUPON_ARCHIVED`.

## Refunds

Four separate steps: **eligibility** (rules below) → **request** (student) → **decision and amount** (admin) →
**gateway execution** (job). Cancelling a booking does none of them.

### Eligibility

Fixed: only a cancelled booking that was paid online, asked for by the person who paid (after a membership transfer that
is still the payer, not the new holder). Otherwise `code` is one of `BOOKING_NOT_CANCELLED`, `NO_PAYMENT`, `PAID_AT_HALL`,
`REFUND_IN_PROGRESS`, `ALREADY_REFUNDED`, `REQUEST_REJECTED`, `NOT_THE_PAYER`.

Set by an admin (`/api/admin/refunds/policy`, Refunds page):

| Rule | Start value | Refused with |
|---|---|---|
| `studentCancellationEnabled`: students can cancel paid bookings | on | `CANCELLATION_DISABLED` |
| `cancelMinNoticeHours`: cancel at least so long before the start date | 0 | `CANCELLATION_TOO_LATE` |
| `refundRequestsEnabled`: students can ask for refunds | on | `REFUND_REQUESTS_DISABLED` |
| `refundMinNoticeHours`: refund only if cancelled so long before the start date | 0 | `CANCELLED_TOO_LATE` |
| `refundRequestWindowDays`: ask within so many days after cancelling | none | `REQUEST_WINDOW_OVER` |

* The start values are what applied before the rules could be set. Unpaid holds can always be given up.
* Each change is a new row in `cancellation_policies`; a cancelled booking is judged by the row in force when it was
  cancelled. Only the on/off switch for requests acts at once on everybody.
* The start date begins at 00:00 in the business time zone.
* The amount is never a rule: an admin decides it for each refund, up to what was paid for that seat.
* An admin refund of a booking that misses a rule needs `outsideRules: true`; the exception is in the refund's history
  and the audit log. The fixed rules above have no exception.

### Lifecycle

```
REQUESTED ──approve──► PENDING ──sent to Razorpay──► PROCESSING ──► SUCCESSFUL
    └──reject──► REJECTED                                   └─────► FAILED ──retry──► PENDING
```

* Refunds SPACZ owes (money captured without a booking) skip the request and start at `PENDING`.
* With `PAYMENT_REFUNDS_ENABLED=false` approved refunds stay `PENDING` and nothing is sent.
* **Never twice.** Each attempt uses the refund reference as Razorpay `receipt` and an idempotency header, and the
  job looks the refund up at Razorpay before creating one. At most one open refund per booking (unique index).
* `SUCCESSFUL` is set only from Razorpay's own status (webhook or poll), never when the call is made.
* Partial refunds reduce the partner's earning in proportion.

### API

| Method & path | Who | Notes |
|---|---|---|
| `GET /api/refunds/eligibility?bookingId` | USER | `{eligible, code, message, maxAmount, refund, cancellation}`; `cancellation` (for a confirmed booking): `{allowed, code, message, refundOutlook}` |
| `POST /api/refunds {bookingId, reason}` | USER | `422 REFUND_NOT_ELIGIBLE`, `409 REFUND_IN_PROGRESS` |
| `GET /api/refunds/me` · `/{id}` | USER | own refunds with status history |
| `GET /api/vendors/me/refunds?studyHallId&status&bookingId` · `/{id}` | VENDOR | read only, own halls only |
| `GET /api/admin/refunds?q&status&source&studyHallId&vendorId&userId&bookingId&from&to` · `/{id}` · `/summary` · `/eligibility?bookingId` | ADMIN | |
| `POST /api/admin/refunds/{id}/approve {amount, note?}` · `/reject {reason}` · `/retry` | ADMIN | audited |
| `POST /api/admin/refunds {bookingId, amount, reason, outsideRules?}` | ADMIN | refund the student did not ask for; `422 REFUND_OUTSIDE_RULES` |
| `GET` · `PUT /api/admin/refunds/policy` | ADMIN | the rules above; audited |

### Turning refunds on

1. In Razorpay, add the events `refund.created`, `refund.processed` and `refund.failed` to the existing webhook.
2. Check the Refunds page in the admin panel: everything already `PENDING` will be sent.
3. Set `PAYMENT_REFUNDS_ENABLED=true` for studyhall-service and restart it. On the server this is fixed to `"false"` in
   `deploy/docker-compose.prod.yml`: change that line and deploy.

## Business decisions (December 2026)

| Question | Decision |
|---|---|
| Refund amount | an admin decides it, never more than was paid; cancellation and refund rules are settings |
| Pay at Hall | the student contacts the study hall; never refunded online |
| After a membership transfer | only the person who paid may ask |
| Coupon after a refund | not given back |
| Coupon and automatic offer together | only for offers an admin allowed it for |
