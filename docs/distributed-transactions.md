# MiniStore — Distributed Transactions

| Field | Value |
|---|---|
| Version | v1.1 |
| Created | 2026-09-21 |
| Updated | 2026-10-30 — TASK-093 removed RESERVED and CANCELLING; see the note below the sequence |
| Covers | TASK-010 — saga design, outbox usage, compensating actions |

## Operations that span services

Three. Everything else is local to one service and needs no saga.

| Flow | Services involved | Pattern |
|---|---|---|
| **Checkout** | `order-service`, `inventory-service`, `payment-service` | Orchestration |
| **Cancellation** | `order-service`, `inventory-service`, `payment-service` | Orchestration |
| **Customer registration** | `customer-auth-service`, `customer-service`, `notification-service` | Choreography |

A saga is not a distributed transaction. There is no rollback and no two-phase commit — each
step commits locally and stays committed. Undoing means running a **new** transaction that
compensates, and a compensation can itself fail.

## Why checkout is orchestrated

`order-service` owns the flow, directs each step, and runs compensations. This confirms the
responsibility `architecture.md` already assigns it.

The deciding factor is failure handling. When payment fails after stock is reserved, something
must know that stock was reserved and must release it. Under choreography that knowledge is
spread across services and nobody owns the sequence; under orchestration the whole flow — happy
path and every compensation — is one readable state machine in one service.

The practical test: **"why is this order stuck?"** Orchestration answers it by reading one
`orders.status` and its `order_status_history`. Choreography answers it by correlating logs
across five services.

Registration is choreographed because there is nothing to compensate. If the welcome email
fails, the account still exists and the email retries. No coordinator is needed for a flow whose
steps cannot invalidate each other.

## Checkout saga

Stock is reserved **before** payment. A customer is never charged for something out of stock —
refunds move real money and deliver an apology instead of groceries.

```mermaid
sequenceDiagram
    participant C as Customer
    participant O as order-service
    participant I as inventory-service
    participant P as payment-service
    participant N as notification-service
    C->>O: POST /orders (checkout)
    O->>I: gRPC stock check
    I-->>O: available
    O->>O: create order, status PENDING
    O->>I: OrderCreated (Kafka)
    I->>I: reserve stock, hold 15 min
    I-->>O: InventoryReserved
    Note over O: status unchanged — see the note below
    O->>P: OrderCreated consumed, payment record created
    C->>P: completes payment at PayPal
    P-->>O: PaymentSucceeded
    O->>O: status PAID, then CONFIRMED
    O->>N: OrderConfirmed
    N->>C: confirmation email
```

**Two statuses this document used no longer exist, and TASK-093 is why.**

`RESERVED` and `CANCELLING` were never among the eight values `ck_orders_status`
permits — PENDING, CONFIRMED, PAID, PROCESSING, SHIPPED, DELIVERED, CANCELLED,
REFUNDED — so writing either would have failed at the database. The eight were
taken as authoritative, being already in a shipped migration.

`CANCELLING` is simply gone: it existed to cover a window the outbox closes. The
status and its `OrderCancelled` event commit in one transaction, so there is no
moment when one has happened and the other has not.

`RESERVED` is gone with a consequence worth stating plainly. **Nothing now marks
"stock is held."** An order stays PENDING from creation until payment settles, so
`InventoryReserved` advances no status — TASK-099 acts on payment events only —
and the storefront cannot distinguish "stock confirmed" from "stock pending" by
status alone. That followed from choosing `PAID → CONFIRMED`: folding RESERVED
into CONFIRMED would have required CONFIRMED to come first, which is the opposite
ordering.

This document had the order as "PAID then CONFIRMED" while TASK-097's expected
result says "PENDING to CONFIRMED to PAID". **`PAID → CONFIRMED` won**, because
payment settling is what causes confirmation rather than following it, so
TASK-097's expected result is the text now superseded.

`PROCESSING` gets a meaning here for the first time: the warehouse is picking.
It is among the eight and appeared in no flow in any document.

### Steps and compensations

| # | Step | Owner | On failure | Compensating action |
|---|---|---|---|---|
| 1 | Stock check (gRPC) | `order-service` | Insufficient stock | None — no order exists yet. Return 409 to the customer. |
| 2 | Create order, status PENDING | `order-service` | Local transaction fails | None — nothing committed. |
| 3 | Reserve stock | `inventory-service` | `InventoryReservationFailed` | `order-service` sets status CANCELLED, emits `OrderCancelled`. Nothing to undo — the reservation never happened. |
| 4 | Create payment record | `payment-service` | Insert fails | Retried by the consumer. `UNIQUE (order_id)` makes a retry safe. |
| 5 | Capture payment | `payment-service` | `PaymentFailed` | **`order-service` emits `OrderCancelled` carrying the reserved lines; `inventory-service` releases the hold.** Status CANCELLED. |
| 6 | Confirm order | `order-service` | Local transaction fails | Retried. The outbox row and status change commit together. |
| 7 | Send notification | `notification-service` | Send fails | Retried, then dead-lettered. **No compensation** — a failed email does not invalidate a paid order. |

Step 5 is the one that matters. It is the only point where a real compensation runs, and it is
the reason this flow is orchestrated.

### The reservation timeout

Stock held at step 3 is released automatically after **15 minutes** if the order has not reached
PAID. Without it, a customer who opens PayPal and closes the tab holds stock forever.

A scheduled job in `inventory-service` scans reservations older than the timeout whose order is
not PAID, releases them, and writes a `RELEASE` row to `inventory_transactions`.

The timeout and `OrderCancelled` can both fire for the same order — a payment that fails at
minute 16. Releasing twice is prevented by the same
`UNIQUE (reference_type, reference_id, type)` constraint that guards double reservation: the
second `RELEASE` insert fails and is ignored.

### COD skips payment capture

Cash on delivery has nothing to capture online. `payment_methods.requires_online_capture` is
false, so the saga goes PENDING → CONFIRMED directly, with a `payments` row created
in status PENDING that settles when the courier collects.

This is why that column exists rather than the flow branching on a hard-coded `"COD"` string.

## Cancellation saga

Cancellation runs the same machinery in reverse, and what it must undo depends on how far the
order got.

| Order status when cancelled | Compensations required |
|---|---|
| PENDING | None. Set CANCELLED. |
| PENDING, with stock already held | Release the stock hold. |
| PAID / CONFIRMED | Release the hold **and refund the payment**. |
| SHIPPED / DELIVERED | **Cancellation refused.** Returns are a separate business process, out of scope. |

| # | Step | Owner | On failure |
|---|---|---|---|
| 1 | Validate the status permits cancellation | `order-service` | Reject with 409. |
| 2 | Set status CANCELLED, emit `OrderCancelled` | `order-service` | Retried; status and outbox row commit together. |
| 3 | Release stock | `inventory-service` | Retried, then dead-lettered. Stock is recoverable by hand. |
| 4 | Refund | `payment-service` | **Retried, then dead-lettered and alerted.** |
| 5 | Set status CANCELLED | `order-service` | Retried. |

### When a compensation fails

A failed refund is the hardest case in the system, and it has no automatic resolution.

The order is cancelled, the stock is back, and the customer's money is not. No further automatic
retry can be trusted to fix it, because the failure may be the provider rejecting the refund
rather than a transient error.

The rule: **stop and alert a human.** The message lands in `payment-events.dlt`, the payment row
keeps status CAPTURED with `refunded_amount` still zero, and `payment_transactions` holds the
full provider response for whoever investigates. Never silently mark an order refunded when no
money moved.

This is the honest limit of sagas. They guarantee that every step is attempted and recorded —
not that every step succeeds.

## Where the outbox pattern is used

Every service that publishes events: `customer-auth-service`, `customer-service`,
`catalog-service`, `inventory-service`, `order-service`, `payment-service`.

Not `address-service` (read-mostly reference data, publishes nothing) and not
`notification-service` (consumes only).

**Resolved by TASK-011.** `internal-identity-service` previously appeared as an outbox owner in
`database-design.md` while `kafka-events.md` assigned it no topic and no event. The table has
been removed: employee dismissal is handled by revoking refresh tokens, and no other service
needs to know about role changes, so there was nothing to publish.

The outbox exists to solve **dual write**. Without it, a service must change its database and
publish to Kafka as two separate operations, and a crash between them leaves state changed with
no event, or an event with no state change. Neither is recoverable, because nothing records that
the pair was meant to be atomic.

With it, the business row and the `outbox_events` row commit in **one local transaction**. A
relay publishes afterwards. A crash before publishing leaves the row unpublished and it is sent
on restart; a crash after publishing but before stamping `published_at` sends it twice, which
consumer idempotency absorbs.

That crash window is precisely why delivery is at-least-once, and precisely why every consumer
in `kafka-events.md` is backed by a database constraint.

## Eventual consistency, and where it is visible

Between `InventoryReserved` being published and `order-service` consuming it, the order is
held in one service and merely reserved-pending in another. The window is milliseconds
normally and minutes if a consumer is down.

Where the customer can see it:

| Situation | What they see | Mitigation |
|---|---|---|
| Order placed, reservation lagging | Order shows PENDING briefly | The UI says "confirming your order", not a stale total |
| Stock display after a purchase | Another customer may briefly see stock that is already reserved | Acceptable — the reservation at step 3 is authoritative and will reject them |
| Payment succeeded, order not yet CONFIRMED | "Payment received, confirming" | Poll or push the status; never claim failure |

The rule for the UI: show **in progress**, never a wrong final state. A spinner is honest; an
order that says CANCELLED and later flips to CONFIRMED is not.

## Open, not decided here

- **Reservation timeout value.** Fifteen minutes is a starting point. A PayPal session that
  routinely takes longer would need it raised; real abandonment data should set it in Phase 10.
- **Partial fulfilment.** The saga assumes an order succeeds or fails whole. Reserving three of
  five items and offering the customer a choice is a different flow and is out of scope.
- **Returns and post-delivery refunds** are explicitly not modelled. Cancellation stops at
  SHIPPED.
