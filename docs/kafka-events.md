# MiniStore — Kafka Event Catalog

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-21 |
| Covers | TASK-008 — topics, payloads, consumer groups, ordering, retry, DLT, idempotency |

## Topics

**Six** topics, one per aggregate. Not one per event type — Kafka guarantees ordering only
*within a partition*, so every event about the same order must share a topic and a key.

> This line read "Five topics" above a table of six until TASK-152 — `audit-events` arrived
> later and only the table was updated. The same drift had put five dead-letter topics in the
> section below, where there are six.

| Topic | Key | Producer | Consumers | Partitions | Retention |
|---|---|---|---|---|---|
| `customer-events` | `customerId` | `customer-auth-service` | `customer-service` | 3 | 7 days |
| `product-events` | `productId` | `catalog-service` | `inventory-service` | 3 | 7 days |
| `inventory-events` | `variantId` | `inventory-service` | `order-service` | 3 | 7 days |
| `order-events` | `orderId` | `order-service` | `inventory-service`, `payment-service`, `notification-service`, `cart-service` | 6 | 30 days |
| `payment-events` | `orderId` | `payment-service` | `order-service`, `notification-service` | 6 | 30 days |
| `audit-events` | `resourceId` | `order-service` | `internal-identity-service` | 3 | 365 days |

**Why `payment-events` is keyed by `orderId`, not `paymentId`:** every payment attempt for an
order then lands in one partition, so a retry after a failure is processed after the failure it
retries.

**Retention is a replay window, not storage.** Each service's database is the source of truth;
Kafka only needs to hold events long enough for a consumer to recover from an outage. Order and
payment get 30 days because reprocessing them has financial consequences and deserves a wider
window.

> **THE RETENTION COLUMN IS NOW THE RUNNING CONFIGURATION — TASK-214, verified by reading it
> back from the broker rather than from the declarations.** All twelve topics carry it:
>
> ```
> audit-events             31536000000 ms  (365 days)
> order-events             2592000000 ms  (30 days)
> payment-events           2592000000 ms  (30 days)
> customer-events          604800000 ms  (7 days)
> product-events           604800000 ms  (7 days)
> inventory-events         604800000 ms  (7 days)
> every {topic}.dlt        2592000000 ms  (30 days)
> ```
>
> **It took two changes, not one, and the reason is worth keeping.** Kafka applies a `NewTopic`
> config **only at creation**, so the `.config(TopicConfig.RETENTION_MS_CONFIG, ...)` now on every
> declaration fixes a *fresh* environment and would have left the existing twelve exactly as they
> were. `infra/kafka/apply-retention.sh` does the `kafka-configs --alter` for those, and verifies
> by asking the broker.
>
> **The values live in one place:** `com.ministore.common.kafka.TopicRetention`. Four topics are
> declared by more than one service and `order-events.dlt` by four of them, so two declarers
> disagreeing about retention would be a silent coin toss — the same "whichever declaration wins
> the race wins permanently" property `TopicDeclarationTest` already guarded for partition counts.
> Letting nobody choose removes the disagreement instead of asserting it afterwards, and that test
> now also checks this table against the shared constants, in milliseconds, so the two cannot
> drift.
>
> **What it was before, because the gap is instructive.** Measured by TASK-153 against a live
> broker: **no `NewTopic` called `.config(...)` at all**, so every topic took
> `log.retention.hours=168` — seven days. Three of the six matched this column by coincidence.
> `audit-events` is the audit trail and kept a fifty-second of its stated year, and **every `.dlt`
> kept 7 days where the dead-letter section below says 30** — so a parked business event, which
> TASK-152 made alertable precisely because it never took effect, was deleted a week later
> whether or not anyone had looked at it.

**Partition counts are chosen deliberately.** Kafka can increase them later but never decrease,
and increasing changes the key-to-partition mapping — which silently breaks ordering for keys
already in flight. Six partitions on the busy topics leaves room to scale consumers without
that migration.

## Envelope

Every message on every topic has the same outer shape. Only `payload` varies.

```json
{
  "eventId": "018f3c9a-7b2e-7c41-9d3f-2a5e8c1b4d60",
  "eventType": "OrderConfirmed",
  "schemaVersion": 1,
  "occurredAt": "2026-09-21T10:15:30.412Z",
  "aggregateType": "Order",
  "aggregateId": "9f1c2e7a-4d88-7b10-a3c5-6e2f9d0b1a73",
  "correlationId": "c1a77f02-3e5b-4a19-8f6d-90b2e4c7d581",
  "payload": { }
}
```

| Field | Purpose |
|---|---|
| `eventId` | The producing service's `outbox_events.id`. **This is the idempotency key.** |
| `eventType` | Which payload shape follows |
| `schemaVersion` | Starts at 1. Additive changes keep the number; a breaking change increments it and consumers handle both until the old one is retired |
| `occurredAt` | When the business fact happened, not when it was published |
| `correlationId` | Constant across every event caused by one user action, so a whole checkout is traceable in logs |

### The schema evolution rule (TASK-147)

**Adding a field is always safe. Removing or renaming one never is.** Every consumer in this
project reads JSON into a record or a `JsonNode`, so an unknown field is ignored and a missing
one arrives as `null` — which means a removal does not fail, it simply makes a value disappear.
That is the whole asymmetry, and the rule follows from it:

| Change | `schemaVersion` | Safe? |
|---|---|---|
| Add an OPTIONAL field | unchanged | Yes. Old consumers ignore it |
| Add a REQUIRED field | unchanged | Yes **for the envelope**, no for the consumer — see below |
| Remove or rename a field | increment | No. Deploy consumers first |
| Change a field's type or units | increment | No. This is the worst case; see below |

**A new field is only additive if every consumer tolerates its absence**, because the two
deployments are never simultaneous. During a rollout, a new consumer reads old events that
predate the field and an old consumer reads new ones that carry it. A field the new consumer
*requires* therefore breaks on replay and on the retention window, not at deployment — which
is later, quieter and harder to attribute. If a consumer cannot work without it, that is a
version increment, whatever the field looks like.

**A type or unit change is the dangerous one, because it does not fail.** `"amount": "125.50"`
becoming `"amount": 125.50` still deserialises in most consumers; so does minor units replacing
major ones. The event is accepted and the number is wrong. This is why
`kafka-events.md` fixes amounts as decimal STRINGS and insists currency travels beside them:
both rules exist so that a silent reinterpretation is impossible.

**Incrementing is a two-deployment dance, not a flag day.** Publish the new version alongside
the old, let consumers handle both, retire the old once the retention window has passed — 30
days for `payment-events`, so a consumer reading from the beginning still sees them. Nothing in
this project has needed it yet; every change so far has been additive, and `PaymentRefunded` in
TASK-107 was a new event type rather than a new version of an existing one, which is the
cheaper move whenever the meaning genuinely differs.

**What enforces the envelope itself:** `AbstractOutboxRelay` is the only code in this project
that calls `kafka.send`, and it wraps every row in `EventEnvelope.of(event)`.
`EnvelopeCoverageTest` in `common` asserts that no service bypasses it and that every service
relay still extends it — because a direct send would publish a bare payload with no `eventId`,
no `eventType` and no `correlationId`, and **nothing would fail**: the producer succeeds and
the consumer reads nulls.

## Payloads

### customer-events

**`CustomerRegistered`** — produced by `customer-auth-service`

```json
{
  "customerId": "9f1c2e7a-...",
  "email": "customer@example.com",
  "fullName": "An Truong",
  "registeredAt": "2026-09-21T10:15:30.412Z"
}
```

Consumed by `customer-service` to create the profile row with the same id, and by
`notification-service` to send a welcome email.

### product-events

**`ProductCreated`** — produced by `catalog-service`

```json
{
  "productId": "3b8d1f04-...",
  "name": "Organic Tomatoes",
  "slug": "organic-tomatoes",
  "unitCode": "kg",
  "status": "ACTIVE",
  "variants": [
    { "variantId": "7c2a...", "sku": "TOM-1KG", "price": "45000.0000", "currency": "VND", "isDefault": true },
    { "variantId": "8d3b...", "sku": "TOM-500G", "price": "25000.0000", "currency": "VND", "isDefault": false }
  ]
}
```

`inventory-service` creates an `inventories` row per variant at the DEFAULT warehouse with zero
stock.

**`ProductUpdated`** — same shape plus `changedFields`

```json
{
  "productId": "3b8d1f04-...",
  "changedFields": ["status", "variants"],
  "name": "Organic Tomatoes",
  "slug": "organic-tomatoes",
  "unitCode": "kg",
  "status": "ARCHIVED",
  "variants": [
    { "variantId": "7c2a...", "sku": "TOM-1KG", "price": "48000.0000", "currency": "VND", "isDefault": true }
  ]
}
```

`changedFields` lets a consumer skip work it does not care about. The full current state is
still sent, so a consumer that missed earlier events converges without a callback.

### inventory-events

**`InventoryUpdated`**

```json
{
  "variantId": "7c2a...",
  "warehouseId": "1a2b...",
  "quantityOnHand": 120,
  "quantityReserved": 8,
  "available": 112,
  "reason": "RECEIPT"
}
```

**`InventoryReserved`**

```json
{
  "orderId": "9f1c2e7a-...",
  "variantId": "7c2a...",
  "warehouseId": "1a2b...",
  "quantity": 3,
  "reservedAt": "2026-09-21T10:15:31.003Z"
}
```

**`InventoryReservationFailed`**

```json
{
  "orderId": "9f1c2e7a-...",
  "variantId": "7c2a...",
  "requested": 3,
  "available": 1,
  "reason": "INSUFFICIENT_STOCK"
}
```

`order-service` consumes both to decide whether the order advances to CONFIRMED or is cancelled.

### order-events

**`OrderCreated`**

```json
{
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "paymentMethod": "PAYPAL",
  "currency": "VND",
  "subtotalAmount": "135000.0000",
  "shippingAmount": "20000.0000",
  "discountAmount": "0.0000",
  "totalAmount": "155000.0000",
  "items": [
    { "variantId": "7c2a...", "sku": "TOM-1KG", "productName": "Organic Tomatoes",
      "unitCode": "kg", "unitPrice": "45000.0000", "quantity": 3, "lineTotal": "135000.0000" }
  ],
  "placedAt": "2026-09-21T10:15:30.900Z"
}
```

Consumed by `inventory-service` to reserve stock, by `payment-service` to create the payment
record, and by `cart-service` to clear the customer's cart — TASK-092 chose an event over a
post-commit REST call from `order-service`, because the outbox already guarantees delivery
whereas that call can fail and leave a placed order beside a full cart.

**`OrderConfirmed`**

```json
{
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "customerEmail": "customer@example.com",
  "customerName": "An Truong",
  "items": [
    { "sku": "TOM-1KG", "productName": "Organic Tomatoes", "quantity": 3,
      "unitPrice": "45000.0000", "lineTotal": "135000.0000" }
  ],
  "totalAmount": "155000.0000",
  "currency": "VND",
  "confirmedAt": "2026-09-21T10:15:32.100Z"
}
```

This payload exists so `notification-service` can render the confirmation email with **zero
callbacks**. That is the whole point of self-contained events.

**`OrderCancelled`**

```json
{
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "customerEmail": "customer@example.com",
  "reason": "PAYMENT_FAILED",
  "cancelledBy": "SYSTEM",
  "items": [ { "variantId": "7c2a...", "warehouseId": "1a2b...", "quantity": 3 } ],
  "cancelledAt": "2026-09-21T10:18:04.220Z"
}
```

Carries `variantId` and `warehouseId` so `inventory-service` can release the reservation without
looking anything up.

**`OrderShipped`** — published since TASK-169, and **two of the fields below are not sent**.

```json
{
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "customerEmail": "customer@example.com",
  "shippedAt": "2026-09-22T08:00:00.000Z"
}
```

> **`trackingNumber` and `carrier` are specified above historically and are NOT populated.**
> Nothing in order-service holds either: there is no tracking number, no carrier, and no column
> for one — the "tracking" in `order_status_history` is the customer-facing status timeline
> (TASK-095), a different thing. Omitting them is the additive-safe direction: a consumer reading
> them gets null, and neither consumer reads them (inventory uses `orderId` to close holds,
> notification uses the customer to address a despatch notice). Adding them later is additive;
> making either **required** would not be. They are left in the record rather than deleted so
> that the next person does not re-specify them believing they are new.
>
> **This event had NO PRODUCER for two phases while two services consumed it.** A comment in
> order-service said "nothing consumes it yet", true when written and false afterwards, and the
> cost was a stock figure that never fell — see `docs/docker.md`'s troubleshooting notes.
> `ProducedEventCoverageTest` now asserts that every consumed type has a producer.

**`OrderDelivered`**

```json
{
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "customerEmail": "customer@example.com",
  "deliveredAt": "2026-09-23T14:32:10.000Z"
}
```

### payment-events

**`PaymentSucceeded`**

```json
{
  "paymentId": "5e7f...",
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "method": "PAYPAL",
  "amount": "155000.0000",
  "currency": "VND",
  "providerReference": "PAYID-M7XYZ...",
  "capturedAt": "2026-09-21T10:16:45.700Z"
}
```

**`PaymentFailed`**

```json
{
  "paymentId": "5e7f...",
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "method": "PAYPAL",
  "amount": "155000.0000",
  "currency": "VND",
  "errorCode": "INSTRUMENT_DECLINED",
  "errorMessage": "The payment method was declined by the issuer.",
  "failedAt": "2026-09-21T10:16:45.700Z"
}
```

**`PaymentRefunded`** (TASK-107)

```json
{
  "paymentId": "5e7f...",
  "orderId": "9f1c2e7a-...",
  "orderNumber": "MS-20260921-0001",
  "customerId": "3b8d1f04-...",
  "method": "PAYPAL",
  "amount": "20.00",
  "currency": "USD",
  "providerReference": "REF-9XY...",
  "refundedAt": "2026-12-06T04:59:34.614Z"
}
```

**This is NOT a `PaymentFailed`, and conflating them would be a real defect.** A failed payment
never took the money, so `order-service` may cancel the order and release the stock. A refund
means money that HAD settled has gone back: the order was real, the goods may already have
shipped, and cancelling it would release stock that physically left the warehouse. The two need
opposite handling, so they are separate events.

**`amount` is what was refunded, which may be less than the payment.** PayPal allows partial
refunds and more than one of them, so the figure comes from the refund rather than the payment;
`providerReference` is the REFUND id, not the capture id, for the same reason.

**Its only trigger today is PayPal's own `PAYMENT.CAPTURE.REFUNDED` webhook.** Nothing in this
project ISSUES a refund — there is no endpoint and no dashboard button, and
`TransactionType.REFUND` has had no writer since TASK-101. This event reports refunds made from
PayPal's dashboard rather than causing them; building the issuing side is a task nobody has
written yet.

`order-service` consumes all three and decides what they mean. `payment-service` never writes an
order status itself — the money boundary stays one-directional.

**Amounts are strings.** JSON numbers are IEEE-754 doubles and cannot represent decimal money
exactly. Every amount is serialised as a decimal string and parsed into `BigDecimal`.

**Currency travels with the price, never separately.** On `product-events` it sits on each
variant, because different products may be priced in different currencies. On `order-events` and
`payment-events` it sits once on the envelope's payload root, because a cart — and therefore an
order and its payment — holds exactly one currency. An amount without its currency is not a
quantity of money; anywhere the two could drift apart, they are kept together.

### audit-events

**`OrderStatusChanged`**

```json
{
  "actorId": "0f3a91c6-...",
  "actorUsername": "an.truong",
  "action": "ORDER_STATUS_CHANGE",
  "resourceType": "ORDER",
  "resourceId": "9f1c2e7a-...",
  "beforeState": { "orderNumber": "MS-20260921-0001", "status": "CONFIRMED" },
  "afterState": {
    "orderNumber": "MS-20260921-0001", "status": "CANCELLED",
    "reason": "We could not fulfil this order",
    "internalNote": "Warehouse mis-picked, absorbed the cost"
  },
  "ipAddress": "203.0.113.7",
  "userAgent": "Mozilla/5.0 ...",
  "occurredAt": "2026-09-21T10:15:30.900Z"
}
```

Consumed by `internal-identity-service`, which owns `audit_logs` and writes one row per event.

**Why an event and not a call.** `audit_logs` belongs to `internal-identity-service`, and no
other service may write to its database. A synchronous POST from `order-service` would be the
dual-write the outbox exists to prevent: the status change commits, the audit call fails, and the
action happened with no record of it — precisely what an audit trail is supposed to make
impossible. A local audit table in `order-service` would be transactional but would split
"exactly one audit record that is queryable" across two databases.

**The field names mirror `audit_logs`' columns deliberately**, so the consumer maps the payload
straight onto a row. `beforeState` and `afterState` are objects rather than JSON strings, because
a string would be escaped on the way out and need unescaping on the way in — the double-encoding
this document warns about for the envelope's own `payload`.

**`occurredAt` is when the action happened, not when it was consumed.** The consumer must use it
rather than `now()`, or every audit row would be stamped with whenever the consumer caught up.

**Only staff actions appear here.** A saga step or a payment consumer advancing an order is not an
override, and `order_status_history` already records every transition with its actor;
`audit_logs` answers the cross-resource question "what did this person do?", which a machine
transition cannot.

**Retention is 365 days**, far longer than the 30 on `order-events`. An audit trail exists to
answer the question nobody thought to ask at the time.

## Consumer groups

One group per service-and-topic pair, named `{service}.{topic}`.

| Group | Topic | Service |
|---|---|---|
| `customer-service.customer-events` | `customer-events` | `customer-service` |
| `inventory-service.product-events` | `product-events` | `inventory-service` |
| `order-service.inventory-events` | `inventory-events` | `order-service` |
| `inventory-service.order-events` | `order-events` | `inventory-service` |
| `payment-service.order-events` | `order-events` | `payment-service` |
| `notification-service.order-events` | `order-events` | `notification-service` |
| `cart-service.order-events` | `order-events` | `cart-service` |
| `order-service.payment-events` | `payment-events` | `order-service` |
| `notification-service.payment-events` | `payment-events` | `notification-service` |
| `internal-identity-service.audit-events` | `audit-events` | `internal-identity-service` |

Separate groups mean each service keeps its own offset and its own copy of the stream. If
`notification-service` falls an hour behind, `inventory-service` is unaffected — they are not
competing for the same messages.

**Two services sharing a `group-id` is the failure this convention exists to prevent, and it is
silent.** Kafka divides a topic's partitions between the members of a group, so a copy-paste that
carries one service's group into another splits the stream: each sees only some of the events,
nothing errors, and both report healthy with near-zero lag. `ConsumerGroupNamingTest` in `common`
asserts that a group's service half is the service declaring it — see TASK-150.

> **TASK-151 removed a row from this table that named a group nothing declares, and TASK-152
> had to finish the job.** The topics table above still listed `notification-service` as a
> `customer-events` consumer, so the two tables contradicted each other — removing a group row
> without correcting the consumer list left exactly the half-truth this document is supposed to
> settle. The row read `notification-service.customer-events`, specified in TASK-008 and never
> built:
> `DomainEventListener` subscribes to `order-events` and `payment-events` only, and its handled
> set is the five order events plus `PaymentSucceeded` and `PaymentFailed`. A welcome email on
> `CustomerRegistered` would be a reasonable feature and is not one this system has. The table
> now lists groups that exist.

## Ordering guarantees

Kafka orders messages **within a partition**, never across a topic. Keying by aggregate id means
every event for one order hits the same partition and is delivered in the order it was produced.

**What is guaranteed:** `OrderCreated` → `OrderConfirmed` → `OrderShipped` for a given order.

**What is not:** anything across topics. `PaymentSucceeded` on `payment-events` has no ordering
relationship to `OrderConfirmed` on `order-events`. Consumers must never assume one arrived
first — they read current state and act, rather than inferring sequence from arrival.

Within a consumer, one partition is processed by one thread. Parallelising across records inside
a partition would discard the guarantee the key layout exists to provide.

**The key is necessary and not sufficient, and the other half is on the PRODUCER side**
(TASK-216). A partition's order is the order of the `send()` calls that filled it — so keying by
aggregate id guarantees ordered *delivery* only while something guarantees ordered *publication*.
Here that something is the outbox relay claiming **whole aggregates**: one replica owns every
unpublished row of an aggregate for the duration of its transaction, and any other replica skips
that aggregate rather than taking the rows the first has not reached yet.

Until TASK-216 the claim took no lock at all, so a second replica of a relay-running service
would have published the same rows concurrently — and an **out-of-order older event is a
different event**, which every idempotency mechanism in the table below accepts and applies late
rather than discarding. A row-level `FOR UPDATE SKIP LOCKED` does not fix it either: measured on
PostgreSQL 17, it hands replica B the very next event of the aggregate replica A is publishing.
See `architecture.md` for the decision and its cost.

## Retry policy

Failures split in two, and treating them identically is the common mistake.

**Non-retryable — straight to the dead-letter topic, no retries.** Malformed JSON, unknown
`eventType`, schema mismatch, a business rule that can never pass. Retrying these wastes time and
blocks the partition behind a message that will never succeed.

**Retryable — transient.** Connection timeouts, a datastore briefly unavailable, deadlocks.

| Stage | Behaviour |
|---|---|
| 1. In-process | 3 attempts, exponential backoff 1s → 2s → 4s |
| 2. `{topic}.retry.5m` | Republished with a 5-minute delay, then retried |
| 3. `{topic}.retry.30m` | Republished with a 30-minute delay, then retried |
| 4. `{topic}.dlt` | Parked for human inspection |

> **Stages 2 and 3 are not implemented, and these two names are not reachable.** Spring Kafka
> names retry topics by index or by delay value, joining the suffix and the value with a
> hard-coded hyphen, so `{topic}.retry.5m` cannot be produced. When these stages are built the
> topics will be `{topic}.retry-300000` and `{topic}.retry-1800000` — the same delays, expressed
> in milliseconds. See Change Log v11.5 for why the stages remain deferred and what building them
> would cost. Stages 1 and 4 ARE implemented, in `common`'s `KafkaErrorHandlingAutoConfiguration`.

Stages 2 and 3 are **non-blocking**: the failing message leaves the main partition so everything
behind it continues. A blocking retry on a busy partition stalls every unrelated message queued
behind it.

## Dead-letter topics

One per source topic — **six, not the five this section used to list.** `audit-events.dlt` was
missing from it, while `internal-identity-service` has declared it since TASK-203; Change Log
v11.0 even records a defect about that exact topic failing to be created. Corrected by TASK-151.

| Dead-letter topic | Declared by | Because it consumes |
|---|---|---|
| `customer-events.dlt` | `customer-service` | `customer-events` |
| `product-events.dlt` | `inventory-service` | `product-events` |
| `inventory-events.dlt` | `order-service` | `inventory-events` |
| `order-events.dlt` | `cart-service`, `inventory-service`, `payment-service`, `notification-service` | `order-events` |
| `payment-events.dlt` | `order-service`, `notification-service` | `payment-events` |
| `audit-events.dlt` | `internal-identity-service` | `audit-events` |

**The CONSUMER declares its own parking space, never the producer.** `{topic}.dlt` cannot say
which consumer failed, so it belongs to whoever failed — which is why `order-events.dlt` has four
declarers and that is correct rather than duplication. The broker runs with
`auto.create.topics.enable=false`, so a declaration is the only thing that makes the topic exist;
co-declarers must agree on partitions and replicas, which `TopicDeclarationTest` asserts because
Kafka never shrinks a topic and whichever service wins the startup race wins permanently.

**An undeclared destination makes the recoverer's own publish fail, and the record it was parking
is dropped instead** — the one mechanism against silent loss becoming another source of it.
`DeadLetterTopicCoverageTest` in `common` asserts that every consumed topic has its DLT declared
by the consumer, because no test inside a service can see what another service failed to declare.
TASK-151 added it after finding `notification-service` — the eleventh service, built five tasks
after the error handler — consuming two topics and declaring neither DLT. Its parking worked
anyway, because three other services declare `order-events.dlt` and `order-service` declares
`payment-events.dlt`: **the rule was being satisfied by coincidence.**

Each dead-lettered message keeps the original envelope and adds headers recording the failing
consumer group, exception class, message, stack trace, and timestamp.

Dead-letter topics have **one partition** against their sources' three or six, being sized for
human inspection rather than throughput. That is why the recoverer resolves to partition **-1**
rather than preserving the source partition: a record from `order-events` partition 4 has nowhere
to go in a one-partition topic, and Spring's default resolver would attempt exactly that. The two
decisions only make sense together.

Retention 30 days. **A non-empty DLT is an alert, not a log** — every message in one is a
business event that never took effect.

## Monitoring lag and dead-letter depth — TASK-152

### Where to look today

**Kafka UI** is the instrument, on `http://localhost:8081` — `kafbat/kafka-ui`, under
docker-compose's `tools` profile, so `docker compose --profile tools up -d kafka-ui`. The cluster
is named `ministore-local`.

It serves both figures over REST, which matters because this project's automated checks cannot
drive a browser:

| What | Where |
|---|---|
| Dead-letter depth | `GET /api/clusters/ministore-local/topics` → `messagesCount` per topic |
| Consumer lag, per group | `GET /api/clusters/ministore-local/consumer-groups/paged` → `consumerLag`, `state`, `members` |

> **`messagesCount` is the count; `offsetMax` is a POSITION.** Summing `offsetMax` across
> partitions overstates depth and reads as a non-empty dead-letter topic when the topic is empty
> — retention has aged the records out while the offsets stay where they were. Measured: every
> `.dlt` here reports `offsetMax` sums of 0–5 and `messagesCount` of 0.

### Why `/actuator/metrics` is NOT exposed, and what would change that

Spring Boot binds Kafka client metrics with no configuration —
`KafkaMetricsAutoConfiguration` is auto-configured by `spring-boot-kafka`, and `micrometer-core`
arrives with `spring-boot-starter-actuator` in `common`. Measured on a running order-service:
**106 `kafka.*` metrics**, including

- `kafka.consumer.fetch.manager.records.lag` — tagged `topic` *and* `partition`,
- `kafka.consumer.fetch.manager.records.lag.avg` / `.lag.max`,
- `kafka.consumer.coordinator.assigned.partitions`.

They are nevertheless **not exposed over HTTP**, and that is deliberate.
`management.endpoints.web.exposure.include` is `health,info` in all eleven services, and
`/actuator/**` is `permitAll()` in all eleven — open on purpose, so `start-all.sh` can see a
service come up. Adding `metrics` to that list would publish topic names, consumer group ids,
request rates, datasource details and JVM internals on an **unauthenticated** port. That is the
same class of disclosure v11.63 removed from the 401 challenge, and it is not worth paying for
observability that Kafka UI already provides.

**Reversal trigger:** Phase 16/17 introduces the monitoring stack. When it does, actuator metrics
move to a separate management port bound to the loopback address, or behind a scraping sidecar —
not onto the open service port. A Prometheus registry (`micrometer-registry-prometheus`) belongs
with that work, not before it; nothing scrapes today, so adding it to all eleven services would
be weight with no reader.

### Two ways lag monitoring reports healthy while nothing is working

**`lag.max` is `NaN` when a consumer has fetched nothing.** Measured, and `/actuator/metrics`
renders it as the string `"NaN"`. Every comparison against NaN is false, so a rule of
`lag.max > 1000` never fires — and neither does `lag.max < 1000`. An alert must treat a
non-numeric lag as unknown, not as healthy.

**The per-topic lag metric does not exist until a fetch returns records, and the endpoint answers
404 rather than zero.** Measured on the same service twice: moments after startup, with all nine
partitions assigned across two groups, the only lag meter registered was
`kafka.consumer.fetch.manager.records.lag.max` — `records.lag` and `records.lag.avg` were
**absent**, and `GET /actuator/metrics/kafka.consumer.fetch.manager.records.lag` returned **404**.
On a consumer that had been running a while, all three existed and `records.lag` carried `topic`
and `partition` tags. The `kafka.*` count itself grew from **89** to **106** as the consumer did
work.

So the metric set is not a fixed schema to build a dashboard against: it is whatever the client
has had cause to report. A scraper polling immediately after a deployment finds nothing, and
nothing is not healthy.

**A consumer that never starts has no lag metric at all.** Lag is reported per *assigned*
partition, so a listener that is switched off, crashed at startup, or gated behind a property
contributes nothing — and **absent is indistinguishable from zero** on any dashboard. This is not
hypothetical: TASK-152 found `order-service`'s `PaymentEventListener` gated on
`ministore.payment-events.enabled`, defaulting to `false` and set nowhere, so it had been off
since TASK-099. Kafka is the only route from payment-service to order-service, so every
`PaymentSucceeded` went into a topic nobody was reading and paid orders stayed at PENDING.
`ListenerGateTest` in `common` now asserts that a fail-closed gate is set explicitly.

### What counts as alertable

| Condition | Why it is an alert rather than a log |
|---|---|
| **Any `.dlt` with `messagesCount > 0`** | Each record is a business event that never took effect. Nothing retries it; replay is manual. |
| **A consumer group whose `members` is 0 while its topic is receiving** | The consumer is gone. Lag will grow silently and no lag *threshold* catches a consumer that never fetched. |
| **A group's `consumerLag` rising monotonically across three consecutive checks** | A single reading is traffic; a trend is a consumer that cannot keep up. |
| **A group in state other than `STABLE` or `EMPTY` for more than a few minutes** | Continuous rebalancing. `kafka.consumer.coordinator.failed.rebalance.rate.per.hour` is the corroborating metric. |
| **A non-numeric (`NaN`) lag on a group with assigned partitions** | Unknown, not healthy. See above. |

`EMPTY` is normal here, incidentally: with no services running, all seven groups that have ever
run report `state=EMPTY, members=0`. It means "the group exists and nobody is in it" — which is
only an alert when the topic is actually receiving.

**Nothing pages anyone today**, and that remains true after this task. The recoverer's ERROR log
line is still the only active signal, as TASK-203 recorded. What TASK-152 adds is a definition of
what to alert on and a measured account of where the figures come from, so that the Phase 16/17
work has something to implement rather than a sentence saying a non-empty DLT matters.

Replay is manual and deliberate: fix the defect, then republish the messages to the source topic.
Consumer idempotency is what makes replay safe.

## Idempotency

Kafka delivers **at least once**. The outbox relay can publish, crash before marking
`published_at`, and publish again on restart. Every consumer must therefore be safe to run twice
on the same message.

The rule: **rely on a database constraint, not on remembering.** An in-memory "have I seen this?"
set does not survive a restart and is not shared across replicas.

**All nine consumers are idempotent, by FOUR different mechanisms — not one.** This table was
rewritten by TASK-153 from `ConsumerIdempotencyTest`'s registry in `common`, which is the
verified source: TASK-149 answered the question per listener by reading the code, and
`DocumentedIdempotencyTest` now fails if this table and that registry disagree.

| Consumer | Mechanism | What makes it idempotent |
|---|---|---|
| `cart-service` ← `order-events` | natural | Clearing a cart is a Redis `DEL`, and deleting a missing key is a no-op |
| `customer-service` ← `customer-events` | natural | `createIfAbsent`, which is the guard in the method name |
| `inventory-service` ← `product-events` | natural | `ensureStockRows` creates only what is absent, so a replay adds nothing |
| `inventory-service` ← `order-events` | unique index | On `inventory_transactions`, **scoped to `reference_type = 'ORDER'`** since V4 — a partial index, because a second manual receipt of the same variant must stay legal |
| `internal-identity-service` ← `audit-events` | unique index | `uq_audit_logs_source_event` on the Kafka event id |
| `notification-service` ← `order-events`, `payment-events` | unique index | **`(sourceEventId, channel)`** plus a caught `DuplicateKeyException` — widened by TASK-114, because one event now produces an in-app AND an email document |
| `order-service` ← `inventory-events` | saga step ledger | `alreadyRecorded(envelope)` against `order_saga_steps`, whose unique constraint uses `NULLS NOT DISTINCT` so two nulls collide (TASK-096) |
| `order-service` ← `payment-events` | saga step ledger | The same `alreadyRecorded` guard on `order_saga_steps` |
| `payment-service` ← `order-events` | idempotency key | Derived from the **order** id, not the event id — TASK-097 found the same order arriving under a different `eventId` |

**The variety is the point.** There is no single pattern to grep for, so "is this consumer
idempotent?" cannot be answered mechanically — it has to be answered per listener and written
down, which is what the registry does and what this table mirrors.

> **THREE ROWS OF THE PREVIOUS VERSION WERE WRONG, AND THEY WERE WRONG IN A PARTICULAR WAY.**
> It claimed `order-service` ← `PaymentSucceeded` was safe because "status transitions are
> guarded; PAID → PAID is a no-op", that `customer-service` relied on "a duplicate violates the
> primary key", and that `inventory-service` ← `ProductCreated` relied on the `inventories`
> primary key. All three are plausible, all three are what you would assume from the schema, and
> none is what the code does — the real mechanisms are a saga step ledger, `createIfAbsent` and
> `ensureStockRows`, none of which ever attempts the insert that would violate anything.
>
> Change Log v11.95 records the same three mistakes being made independently in
> `ConsumerIdempotencyTest`'s first draft, written from inference, where **all three tests
> passed** — a registry only checks that a line exists, never that it is true. Reading the code
> gave different answers both times. Two rows were also simply stale: the partial index arrived
> in V4 and the compound notification index in TASK-114. And two listeners were **missing
> entirely**, cart-service's and order-service's inventory consumer, so the table described seven
> of nine.

The constraint-backed rows were specified in TASK-006, before this catalog existed. The point
stands for them: **rely on a database constraint, not on remembering.** The natural and
ledger-based rows are the ones that needed reading rather than assuming.

## The outbox relay

Each producing service writes the business row and its `outbox_events` row in **one local
transaction**, so an event cannot exist without the state change that caused it, or the reverse.

A relay polls unpublished rows using the partial index
`(created_at) WHERE published_at IS NULL`, publishes to Kafka, and stamps `published_at`. The
outbox row's id travels as `eventId`.

The crash window between publishing and stamping is precisely why delivery is at-least-once, and
precisely why the table above exists.

## Open, not decided here

- **Saga orchestration vs choreography.** This catalog fixes which events exist and who consumes
  them; whether the checkout flow is coordinated by an orchestrator or emerges from choreography
  is TASK-010.
- **Topic provisioning.** Partition counts and replication factor are stated here; how topics are
  actually created — broker auto-create, an init container, or infrastructure-as-code — belongs
  with Phase 3.
