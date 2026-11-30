# MiniStore — Design Documentation

Phase 0 output. Every architectural decision made before any application code is written.

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-22 |
| Covers | TASK-011 — consolidate and review the Phase 0 document set |
| Status | Phase 0 complete |

## Read in this order

| # | Document | Answers | Task |
|---|---|---|---|
| 1 | [architecture.md](architecture.md) | Which services exist, what each is responsible for, and what each explicitly does not do | TASK-002, 003, 005, 007 |
| 2 | [database-design.md](database-design.md) | Who owns which table, on which engine, with full column specs and ERDs | TASK-005, 006, 007, 003 |
| 3 | [service-communication.md](service-communication.md) | Who calls whom, over REST, gRPC or Kafka, and why | TASK-004 |
| 4 | [authentication.md](authentication.md) | How customers and employees log in, and how the two domains stay separate | TASK-007 |
| 5 | [kafka-events.md](kafka-events.md) | Every event, its payload, its consumers, and how redelivery is survived | TASK-008 |
| 6 | [distributed-transactions.md](distributed-transactions.md) | What happens when a multi-service operation fails halfway | TASK-010 |
| 7 | [caching.md](caching.md) | What Redis holds, for how long, and what must never be cached | TASK-009 |

Start at 1 and 2 — the rest assume you know which services exist and who owns what data.

## The system in brief

**Eleven services**, no optional service accepted for the first build. Each owns its data
outright; no service reads another's database.

**Three datastore engines.** PostgreSQL by default, because orders, payments and inventory need
real transactions. MongoDB for notifications, where payload shape varies and nothing joins.
Redis in two separate deployments — one evictable for cache, one non-evictable for carts,
because a shared instance would evict customers' carts under memory pressure.

**35 tables.** 33 approved by TASK-006, plus `internal_refresh_tokens` from TASK-007 and
`product_reviews` from TASK-003.

**Two account domains** with separate signing key pairs, so a customer token fails signature
verification at a dashboard endpoint before any claim is read.

**Five Kafka topics**, one per aggregate rather than one per event type, so events about the
same order share a partition and stay ordered.

**Checkout is an orchestrated saga** run by `order-service`. Stock is reserved before payment,
held 15 minutes, and released by compensation or timeout.

**Price carries its own currency.** Each product variant is priced in its own ISO 4217 currency,
set on the dashboard. A cart adopts the currency of its first item and refuses anything priced
differently, so no conversion ever happens and no exchange-rate machinery exists.

## Decisions and where they live

| Decision | Recorded in |
|---|---|
| Eleven services; a dedicated `address-service` (Q-004) | architecture.md |
| Optional services rejected or deferred, with reversal triggers (Q-001) | architecture.md |
| Catalog on PostgreSQL + JSONB (Q-005) | database-design.md |
| Redis carts, PostgreSQL wishlists (Q-006) | database-design.md, caching.md |
| Separate signing keys; validation at gateway **and** service | authentication.md |
| Service-to-service auth: user token plus service token (Q-003) | authentication.md |
| gRPC on two hot paths only; gateway aggregates | service-communication.md |
| Reads synchronous, writes asynchronous | service-communication.md |
| Orchestration for checkout, choreography for registration | distributed-transactions.md |
| Event-driven invalidation with a TTL safety net | caching.md |
| Per-product currency; one currency per cart (TASK-196) | architecture.md, database-design.md |

## Contradictions found and fixed by this review

| Found | Resolution |
|---|---|
| `internal-identity-service` owned an `outbox_events` table but published no event anywhere | Table removed. Nothing needed publishing — dismissal is handled by revoking refresh tokens |
| Category tree cache could only expire by TTL, leaving a rename invisible for six hours | Direct eviction on write. An event would have had exactly one consumer: its own producer |
| TASK-048 marked `Blocked — see Q-003` after Q-003 was resolved | Status corrected |
| TASK-066 marked `Blocked — see Q-001` after Q-001 was resolved | Status corrected |

## Still open

Two questions remain. Neither blocks Phase 0, and each is recorded against the task it affects.

| Question | Blocks | Needed by |
|---|---|---|
| **Q-002** — Eureka and Spring Cloud Config, or Docker Compose DNS plus Kubernetes DNS and ConfigMaps? | TASK-033 | Phase 3 |
| ~~**Q-007** — PayPal sandbox credentials~~ | ~~TASK-104~~ | **RESOLVED, TASK-104** |
| **Q-008** — datastores in-cluster or managed | TASK-173 | Phase 17 |

**Q-007 IS RESOLVED IN BOTH ITS HALVES.** The currency half was answered by TASK-196: currency
is a per-product attribute set on the dashboard, not a single store-wide setting. The two parts
that remained are now done too — the sandbox credentials are in `infra/.env` (git-ignored, and
a live token call succeeds), and **which currencies this account settles was MEASURED rather
than assumed: USD and EUR yes, VND no.** See the `supported-currencies` decision in
`architecture.md`, including why VND's first error message is the wrong one.

Smaller items are recorded in each document's own "Open, not decided here" section — key
rotation cadence, email verification enforcement, the reservation timeout value, partial
fulfilment, and returns.

## What this does not cover

Deliberate omissions, so their absence is not mistaken for oversight.

- **Returns and post-delivery refunds.** Cancellation stops at SHIPPED.
- **Partial fulfilment.** An order succeeds or fails whole.
- **Multi-warehouse allocation.** The schema supports many; one DEFAULT warehouse is seeded.
- **Promotions.** `orders.discount_amount` exists so the column need not be added later, but
  nothing computes it.
- **Carrier integration.** `order-service` records a tracking number; no carrier API is called.

Each has a reversal trigger written down where it was decided.

## Ready for Phase 1

The plan is clear enough for implementation to begin. Phase 1 is the development environment —
JDK 17, Docker, Node, and the Angular CLI — followed by Phase 2, the repository structure and
Maven parent POM.
