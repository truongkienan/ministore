# MiniStore — Service Communication

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-21 |
| Covers | TASK-004 — service communication matrix |

## The rule

Every edge in this system uses one of three mechanisms, chosen by asking two questions:
*is a human waiting for the answer?* and *does the caller need the result to proceed?*

| Mechanism | Use when | Cost of choosing it |
|---|---|---|
| **REST** | A client is calling in, or an internal call is infrequent and not latency-critical | Verbose on the wire; no schema enforcement |
| **gRPC** | An internal synchronous call sits on a hot path where latency matters | Protobuf schemas, code generation, no curl or browser for debugging |
| **Kafka** | A state change happened and other services need to know, but the caller must not wait | Eventual consistency; every consumer must be idempotent |

**Default to REST.** gRPC and Kafka each need a reason.

## Matrix

### Client edges — REST

| From | To | Mechanism | Purpose |
|---|---|---|---|
| Angular client app | `api-gateway` | REST / HTTPS | All storefront traffic |
| Angular dashboard app | `api-gateway` | REST / HTTPS | All internal traffic |

Browsers speak HTTP. gRPC-Web would need a proxy and buys nothing here.

### Gateway edges — REST

| From | To | Mechanism | Purpose |
|---|---|---|---|
| `api-gateway` | `customer-auth-service` | REST | Customer register, login, logout, refresh |
| `api-gateway` | `internal-identity-service` | REST | Employee login; role, permission, and assignment management |
| `api-gateway` | every business service | REST | Route the request, forward validated claims |

The gateway validates the JWT **locally** using the issuer's public key, refreshed periodically
from a JWKS endpoint. It does not call an auth service per request — that would put a network
hop in front of every single API call.

TASK-007 confirmed this and added a second layer: **each service validates the token again**,
independently, because network position is not authentication. See `authentication.md`.

**Dashboard permission checks do not call `internal-identity-service` either.** The employee's
effective permissions are resolved once at login, carried in the token, and cached in Redis
(TASK-009). The join across `internal_user_roles` → `role_permissions` → `permissions` runs on
login and on any role change, not on every protected request. Revoking a role invalidates the
cache entry so the change takes effect before the token expires.

The two identity services never talk to each other. That is the point of two separate account
domains — they share no table, no token audience, and no call path.

### Internal synchronous — gRPC

Three edges. All sit on the checkout critical path, where a customer is waiting.

| From | To | Purpose | Why gRPC |
|---|---|---|---|
| `cart-service` | `catalog-service` | Price and product detail lookup | Called on every cart render; the cart stores only `variant_id` and quantity, so price must be fetched live. Latency is visible to the customer. |
| `order-service` | `catalog-service` | Authoritative price and product detail at checkout | The only source of money on the order. `order_items` snapshots sku, product name, variant name, unit code and price from this one call — `product_lookup.proto` carries all five precisely so it can. Added by TASK-091: this edge was missing from the table even though the absent-edges section below says order-service never calls catalog *"after placement"*, which only makes sense if it calls it during checkout. |
| `order-service` | `inventory-service` | Stock availability check | Called during checkout validation. Must answer before the order is accepted. |

Everywhere else internal, REST is enough — the call is rare, or nobody is waiting on it.

### Internal synchronous — REST

| From | To | Purpose | Why not gRPC |
|---|---|---|---|
| `customer-service` | `address-service` | Validate `ward_code` when an address is saved | Addresses are written rarely. Not a hot path. |
| `order-service` | `customer-service` | Fetch the resolved address to snapshot at checkout | Once per order, not per page view. |
| `order-service` | `cart-service` | Read the cart contents at checkout | Once per order. |
| `order-service` | `customer-service` | Fetch the caller's own profile for the `customer_email` and `customer_name` snapshots | Once per order. In no plan before TASK-091 — the access token carries an `email` claim but no name, and a claim is only accurate as of issue, so an email changed minutes earlier would be snapshotted stale onto a permanent financial record. One call gives both fields, both current. This makes checkout a FIVE-call path, not four. |

### Asynchronous — Kafka

| Producer | Event | Consumers |
|---|---|---|
| `customer-auth-service` | `CustomerRegistered` | `customer-service` (create profile), `notification-service` (welcome email) |
| `catalog-service` | `ProductCreated`, `ProductUpdated` | `inventory-service` (create stock rows for new variants) |
| `inventory-service` | `InventoryReserved`, `InventoryReservationFailed`, `InventoryUpdated` | `order-service` (advance or fail the order) |
| `order-service` | `OrderCreated` | `inventory-service` (reserve stock), `payment-service` (create the payment record) |
| `order-service` | `OrderConfirmed`, `OrderCancelled`, `OrderShipped`, `OrderDelivered` | `notification-service`; `OrderCancelled` also releases stock in `inventory-service` |
| `payment-service` | `PaymentSucceeded`, `PaymentFailed` | `order-service` (transition status), `notification-service` |

This table fixes only *who talks to whom, and how*. Topic names, payload schemas, consumer
groups, partition keys, ordering guarantees, retry policy, dead-letter topics, and the
idempotency mechanism are specified in `kafka-events.md` (TASK-008).

## Reads are synchronous, writes are asynchronous

`order-service` touches `inventory-service` twice during checkout, by two different mechanisms.
This looks inconsistent and is deliberate:

| Step | Mechanism | Why |
|---|---|---|
| **Check** — "are 3kg available?" | gRPC | Read-only. The customer is waiting and needs an immediate answer before the order is accepted. |
| **Reserve** — "hold 3kg for order X" | Kafka (`OrderCreated` → `InventoryReserved` / `InventoryReservationFailed`) | A write that participates in the checkout saga. It must be retryable, idempotent, and recoverable if `inventory-service` is briefly down. |

A synchronous reservation would couple order acceptance to inventory's uptime and leave no
record to retry if the call timed out mid-write. The check gives fast feedback; the reservation
gives durability. The `UNIQUE (reference_type, reference_id, type)` constraint on
`inventory_transactions` is what makes the asynchronous half safe under at-least-once delivery.

## Aggregation happens at the gateway

The shop page shows price and stock together, and they live in different services.

```
Angular  ──→  GET /api/v1/shop/products
                    │
              api-gateway
                    ├──→  catalog-service    (name, price, images)
                    └──→  inventory-service  (available quantity)
                    │
              one merged response
```

The frontend makes one request. The two-service split stays invisible to it, and no client
reimplements the merge. This is the TASK-005 rule — no service reads another's database — being
satisfied in the API layer instead of in SQL.

## Edges that deliberately do not exist

Absent edges carry as much design intent as present ones.

- **No service reads another service's database.** Ever. Not for reports, not for joins.
- **`inventory-service` never calls `catalog-service`.** It holds `variant_id` and quantities;
  it has no need for names or prices.
- **`order-service` never calls `catalog-service` after placement.** Everything it needs was
  snapshotted into `order_items` at checkout.
- **`notification-service` calls nobody.** It is a pure Kafka consumer. Everything it needs
  arrives in the event payload.
- **`payment-service` never writes to `order-service`.** It publishes `PaymentSucceeded` and
  lets `order-service` decide what that means, keeping the money boundary one-directional.

```mermaid
flowchart LR
    CLIENT[Angular client] -->|REST| GW[api-gateway]
    DASH[Angular dashboard] -->|REST| GW
    GW -->|REST| CAT[catalog-service]
    GW -->|REST| INV[inventory-service]
    GW -->|REST| CART[cart-service]
    GW -->|REST| ORD[order-service]
    GW -->|REST| PAY[payment-service]
    CART -->|gRPC| CAT
    ORD -->|gRPC| INV
    CUS[customer-service] -->|REST| ADDR[address-service]
    ORD -->|REST| CUS
    ORD -->|REST| CART
    AUTH[customer-auth-service] -.->|CustomerRegistered| CUS
    CAT -.->|ProductCreated| INV
    ORD -.->|OrderCreated| INV
    ORD -.->|OrderCreated| PAY
    INV -.->|InventoryReserved| ORD
    PAY -.->|PaymentSucceeded| ORD
    ORD -.->|OrderConfirmed| NOTIF[notification-service]
    PAY -.->|PaymentFailed| NOTIF
```

Solid lines are synchronous; dotted lines are Kafka events.

## Open, not decided here

- Nothing remains open in this document. **Service discovery** was resolved by TASK-033:
  services resolve each other through platform DNS, with no registry. See the decision record
  in `architecture.md`.

Two items previously listed here were resolved by TASK-007 and now live in `authentication.md`:
token validation happens at the gateway *and* again in each service, and service-to-service
calls propagate the user's token for user-initiated work while using a dedicated service token
for event-driven and background work (Q-003).

## Where the protos live

Every `.proto` in the system is in the `services/contracts` module, generated once and
depended on by both the owning server and every client. TASK-199.

The table above lists "Protobuf schemas, code generation" as a cost of choosing gRPC. This is
the other half of that cost: a wire contract has two sides, and the only way they cannot
disagree is for there to be one definition.

It was not always so. TASK-197 Stage 3 copied `product_lookup.proto` into `cart-service`
deliberately, because extracting it then would have meant refactoring `catalog-service` and
`inventory-service` inside a task about carts. The trigger recorded for undoing that was a
second client needing a proto that already existed elsewhere — which TASK-085 is, so the
extraction happened before that task rather than after.

**A copy is safe only while something exercises the real server.** Protobuf tolerates
compatible drift silently; incompatible drift fails at runtime, not at compile time. That is
why the verification for TASK-199 was not a green build but a live gRPC call returning
byte-identical results, and why the same should be true of any future change to a contract.

The generated package names the contract's **owner**, not the module that generates it:
`com.ministore.catalog.grpc` and `com.ministore.inventory.grpc`, both produced by `contracts`.
A client importing `com.ministore.catalog.grpc` is reading catalog's contract, which is the
fact worth making visible at the import site.
## How these edges fail

The matrix above says which transport each edge uses and why. It does not say what happens
when the far side is unreachable, and that is a per-edge decision rather than a policy —
TASK-085 is where two edges on one request first needed different answers.

| Edge | Unreachable | Why |
|---|---|---|
| `cart-service` → `catalog-service` (`ProductLookup`) | **503** | A cart without prices is unusable. The shopper cannot decide anything, and `order-service` snapshots price at checkout — so a stale or absent price means showing one number and charging another. |
| `cart-service` → `inventory-service` (`StockCheck`) | **Degrade** | A cart without stock warnings is complete and correct. The warning is advisory; stock is enforced at checkout regardless. Failing the page for a missing advisory trades a working cart for no cart. |
| `customer-service` → `address-service` (ward validation) | 500 today | The intent recorded in `AddressHierarchyClient` is that an outage "must not look like bad customer input", but it throws `IllegalStateException`, which reaches the `Exception` catch-all. Should be 503. Known, not yet fixed. |

Degrading means **returning no answer, never a fabricated one.** `StockCheckClient` returns
an empty map on failure, and the cart response carries `availabilityKnown: false` with each
line's `available` and `sufficient` as JSON `null`. Null means "could not ask", which is not
the claim "none in stock" — a client must distinguish them, and asserting a fact we do not
have would be worse than admitting we lack it.

**A defect worth remembering from building this.** `StockCheckClient` originally caught only
`StatusRuntimeException`, and that is not sufficient. The service token is fetched *inside*
`BearerTokenAuthenticationInterceptor`, so a token failure arrives as
`UpstreamUnavailableException` rather than as a gRPC status — escaping the catch and turning
an advisory check into a 503. In production it was masked, because `ProductLookupClient`
needs the same token and fails first, where a 503 *is* correct. A guarantee that holds only
because of call ordering is not a guarantee. Any client that degrades must catch what its
*interceptors* throw, not only what the RPC throws.
