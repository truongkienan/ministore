# MiniStore — End-to-End Scenario Catalogue

TASK-182. The scenarios Phase 19 executes, each with preconditions, steps, and **expected
observable results across every affected service**.

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-12-13 |
| Covers | TASK-182, and the scripts for TASK-183 — TASK-188 |
| Status | Written 2026-12-13, **before any of it was executed** — see below. Executed 2026-12-14 — 2026-12-18. |
| Executed | E2E-01 ✅, E2E-03 ✅, E2E-05 ✅, E2E-06 ✅, E2E-04 ✅. **E2E-02 — the capture path only**: the webhook step has never received a genuine delivery. |

## What this document is, and what it is not

It is the **specification** of the end-to-end runs: what to do, and what must be true afterwards
in each service that the flow touched. It is deliberately written before the runs, so that a run
cannot quietly redefine success once its result is known.

**That ordering is the point, and it is now a historical fact rather than a promise.** The
specification was written on 2026-12-13 and the first run happened on 2026-12-14, so no
expected result here was written with its outcome already known. **The steps and expected
results below must not be edited to match what a run did** — if a run disagrees with this
document, the disagreement is the finding and belongs in the Change Log. `E2EScenarioCatalogueTest`
asserts that this paragraph still says so, which is a guard that survives execution where the
old one ("nothing here has been executed yet") expired the moment TASK-183 ran and then went on
being asserted for four days.

It is **not** a replacement for the automated suite. `docs/testing.md` records what the four
layers already own: 2,084 automated tests, each inside the service it covers. These scenarios
exist for the one thing no per-service test can see — **whether the services agree with each
other after a real flow.** Every defect Phase 16 and 17 found was of that kind.

## How to read a scenario

**Preconditions** are system state, not setup steps. If a precondition is false the scenario
does not run; it is not "arranged" on the fly, because arranging it is usually the thing under
test somewhere else.

**Steps** name the endpoint, not the UI control, so a run is reproducible from a terminal. Both
Angular apps are same-origin in production, so a browser run and a `curl` run hit the same paths.

**Expected observable results** means a thing a *second* party can check: a row, a document, a
Kafka record, an HTTP status. "The service logged it" is not observable in this sense — a log
line is evidence of intent, not of effect.

**`→` marks a result a different service owns than the one the step called.** Those are the
interesting lines. A scenario with no `→` is a unit test wearing a costume.

## Shared preconditions

These hold for every scenario below unless it says otherwise.

| # | Precondition | Why it is stated rather than assumed |
|---|---|---|
| P1 | All eleven services and all five datastores are Running **and Ready** | A pod that is Running but not Ready has no Service endpoints, which presents as the *other* service being down (v14.0) |
| P2 | At least one **published** product exists with a **variant** and **non-zero stock** | A product is invisible to the storefront until published, and answers 404 rather than 403 so that 403 cannot confirm it exists (v11.21). Stock starts at zero and only `POST /api/v1/admin/stock/adjust` changes it (v11.22) |
| P3 | The ward used by the address step exists in `address_hierarchy` | The hierarchy is **three tiers — there is no district level**, abolished in 2025 (v11.37). The development fixture's four ward codes are **invented**; TASK-053 still gates real data |
| P4 | An internal account exists with the permissions the dashboard steps need | ADMIN, CATALOG_MANAGER and ORDER_MANAGER are the only **seeded** roles; there is no seeded SUPPORT_AGENT (v11.19) |
| P5 | For any PayPal scenario, the product's currency is one PayPal will **settle** | **Measured: VND returns 422 `CURRENCY_NOT_SUPPORTED`**, and the decimals rule fires first, so a VND cart reports `DECIMALS_NOT_SUPPORTED` and acting on it leads nowhere (v11.74). The dev catalogue's only product is VND-priced, so a PayPal run needs a USD product created first |

## E2E-01 — Registration through delivery, Cash on Delivery (TASK-183)

**Preconditions:** P1, P2, P3. No account for the email used.

| # | Step | Expected observable result |
|---|---|---|
| 1 | `POST /api/v1/auth/customers/register` | 201. → **customer-auth-service** writes the credential row; **no tokens are returned** — the client signs in afterwards (v11.32) |
| 2 | Wait for the profile | → **customer-service** has a `customers` row, arriving **by Kafka ~1–2s later** (TASK-081). **In that window `POST /me/addresses` 404s while `GET /me/addresses` answers `200 []`** — the one retryable 404 in the client (v11.40) |
| 3 | `POST /api/v1/auth/customers/login` | 200 with an access token, and a **refresh token as an `HttpOnly` cookie**, not in the body (TASK-209). `withCredentials` is required or the cookie is discarded with nothing logged |
| 4 | `GET /api/v1/shop/products?q=…` | 200. **`sort` must be omitted, never defaulted** — the service picks `relevance` when searching and `name` when browsing, and sending `sort=name` returns searches alphabetically with every result still plausible (v11.33). Search does **no stemming** |
| 5 | `GET /api/v1/shop/products/{slug}` | 200 for a published product; **404, not 403, for an unpublished one** |
| 6 | `POST /api/v1/cart/items` | 200/201. **This endpoint ADDS a quantity where `PATCH` SETS one**, and past the 999 cap both answer `QUANTITY_LIMIT` while **the ADD has already clamped the line** — so the add path must re-read (v11.35). → **catalog-service** over gRPC for the variant, → **inventory-service** over gRPC for stock, → **internal-identity-service** over REST for the service token. **A missing one of the three is `503 UPSTREAM_UNAVAILABLE` exactly like the other two; only the log names which** (v13.1) |
| 7 | `GET /api/v1/addresses/countries/{code}/provinces` → `/provinces/{code}/wards` | 200. List endpoints return **zero-padded strings** (`"01"`); the ward **resolve** endpoint returns **numbers** (`1`). Comparing one against the other to preselect a dropdown fails silently (v11.37) |
| 8 | `POST /api/v1/customers/me/addresses` | 201. → **address-service** is called on write to validate `ward_code`; there is **no database foreign key**, by design (TASK-005) |
| 9 | `POST /api/v1/orders` with `Idempotency-Key` and non-empty `expectedPrices` | **201 creates, 200 replays the original order with an identical body** — treating only 201 as success shows an error for an order that exists (v11.37). `expectedPrices` strings must pass through **unparsed**: the server compares with `compareTo`, so `125.5` and `125.5000` differ (v9.7) |
| 10 | Choose Cash on Delivery | 200. → **payment-service** writes a `payments` row via its Kafka consumer; COD is event-driven only (TASK-103) |
| 11 | Dashboard: advance the order to DELIVERED | → **order-service** records each transition in `order_status_history`, and **`allowedTransitions` comes from the API, never from the status name** — DELIVERED still allows PAID for COD, and SHIPPED allows only DELIVERED (v11.23) |
| 12 | Attempt DELIVERED → CANCELLED | **Refused.** A delivered order is final, and the machine needs `orders.delivered_at` to know it: **a graph keyed on status alone cannot express this**, because PAID means one thing before delivery and another after (v11.54) |

**Cross-service results to verify afterwards — see the matrix under E2E-04.**

## E2E-02 — The same flow paying through PayPal (TASK-184)

**Preconditions:** P1, P2, P3, **P5**, and `PAYPAL_CLIENT_ID` / `PAYPAL_CLIENT_SECRET` present in
git-ignored `infra/.env`.

| # | Step | Expected observable result |
|---|---|---|
| 1 | Steps 1–9 of E2E-01 | As above. **The order is created BEFORE the shopper leaves for PayPal** — creating it on the way back loses every abandoned payment, and a shopper who paid then lost connection would be charged for an order nothing recorded. **An unpaid order is recoverable; a payment with no order is not** (v11.91) |
| 2 | `POST /api/v1/payments/{orderId}/paypal` | 200 with an approval link. Authorized **by ownership in the controller**, because a customer token carries no roles (v11.79) |
| 3 | Approve in the browser | PayPal redirects back. **The return page takes the order id from `sessionStorage`, never from PayPal's `?token=`** — a crafted link would otherwise have a signed-in shopper capture someone else's order (v11.91) |
| 4 | `POST /api/v1/payments/{orderId}/paypal/capture` | 200. **Read the CAPTURE, never the order around it**: on capture the ORDER goes `COMPLETED` whether or not money settled, while the CAPTURE carries `PENDING` for a bank-funded eCheck. The ids differ and only the capture's is refundable (v11.79) |
| 5 | If the capture is `PENDING` | **AUTHORIZED, never CAPTURED**, and **nothing is published** — the webhook resolves it later (v11.81). A `settled: false` capture shown as "paid" is the defect TASK-105–108 exist to prevent |
| 6 | PayPal webhook arrives | → **payment-service** verifies the signature over the **exact JSON text** — a re-serialised body is equal in meaning and different in bytes (v11.80). **The endpoint is inert until a listener is registered**, which needs a publicly reachable URL |
| 7 | On success | → **order-service** consumes `PaymentSucceeded`. **Kafka is the only route between them**, which is why TASK-152's disabled consumer left every paid order PENDING (v11.98) |

**Not signed off and recorded as such:** the eCheck variant, and `PAYMENT.CAPTURE.REFUNDED`'s
shape — for that event **PayPal's `resource.id` is the REFUND id**, and the capture comes from
the `up` link; using `resource.id` finds no payment and silently never applies it (v11.81).

## E2E-03 — Failure and compensation (TASK-187)

Each runs from a completed E2E-01 precondition set.

| Scenario | Trigger | Expected observable result |
|---|---|---|
| Out of stock | Check out a quantity above `on_hand` | `409 INSUFFICIENT_STOCK`. **Six of checkout's eight rejections are CART problems** fixed by going back, not by editing the address, and all eight are 409s with **no `fieldErrors`** — the code is the only signal (v11.37) |
| Payment failure | Force a declined capture | → payment-service publishes `PaymentFailed`; → order-service may cancel and **release stock**. **A refund is not a failure**: a failure never took the money, where a refund undoes a completed order whose goods may have shipped (v11.81) |
| Payment timeout | Stall the PayPal call past the 10s read timeout | **No automatic retry, deliberately.** A timed-out capture has an **unknown** outcome, not a failed one, and the webhook resolves it regardless of what happened to our HTTP response (v11.82) |
| Double capture | Two concurrent capture requests | **One charge, one `payment_transactions` row.** The already-CAPTURED check is correct sequentially and is a race without `SELECT … FOR UPDATE`; **PayPal's `PayPal-Request-Id` is the backstop, not the mechanism** (v11.82) |
| Customer cancellation | Cancel a PENDING order | → stock released, → `OrderCancelled` published. **notification-service renders it** — a branch nothing had ever executed before TASK-116 (v11.90) |
| Service down mid-saga | Stop inventory-service during checkout | `503 UPSTREAM_UNAVAILABLE`, the saga step ledger left consistent. `TransientRetry` gives each attempt a **fresh deadline**, because **a gRPC deadline covers the entire RPC including every retry attempt** (v13.2) |
| Redelivery | Replay a consumed Kafka record | **No duplicate effect.** All nine consumers are idempotent by **four different mechanisms** — unique index, idempotency key, saga step ledger, and operations idempotent by nature — so **there is no single pattern to grep for** (v11.95) |
| Poisoned message | Publish an unparseable record | Parked in `<topic>.dlt` with its **original bytes**, and a good message behind it on the **same partition** is still processed (v12.0). **The consumer declares its own parking space**, or the recoverer's publish fails and the record is lost (v11.97) |

## E2E-04 — Cross-service side effects (TASK-185)

After any completed purchase, these must agree. **This is the matrix the whole catalogue exists
for**: each row is owned by a different service, and no per-service test can compare them.

| Service | What to read | Must be true |
|---|---|---|
| order-service | `orders`, `order_items`, `order_status_history` | One order; items **snapshot sku, name and price**, so the order still displays correctly if a variant is archived |
| inventory-service | `inventories`, `inventory_transactions` | Reserved then decremented; **`reserved ≤ on_hand` is a CHECK constraint**, and removing units already reserved is refused with the reserved quantity named (v11.22) |
| payment-service | `payments`, `payment_transactions` | Exactly one captured transaction per capture; amount and **currency** match the order's, which inherited from the cart |
| notification-service | `notifications` | **Two documents per event — IN_APP and EMAIL** — and the EMAIL one is a **delivery record, not a message**, so an unfiltered list shows everything twice (v11.89) |
| internal-identity-service | `audit_logs` | One row per dashboard action, action name **UPPER_SNAKE**, enforced by `ck_audit_logs_action_upper_snake` because the audit filter is an **exact match** — a second convention makes rows **unfindable** rather than untidy (TASK-210) |
| every producer | `outbox_events` | Every row has `published_at` set. **An outbox table with no relay is completely silent**: the write commits, rows pile up, health stays green, and the first symptom is an order that never progresses (v11.94) |
| Kafka | the topics and their `.dlt` | Per-aggregate ordering held; **`.dlt` empty**. Note **retention is 7 days, not the documented 30** — no `NewTopic` here calls `.config(...)` — so a parked record is deleted after a week (v11.99, TASK-214) |

## E2E-05 — Dashboard administrative flows (TASK-186)

**Preconditions:** P1, P4.

| # | Step | Expected observable result |
|---|---|---|
| 1 | Internal login | 200. **Every internal user's first login forces a password change** — the administrator constructor sets `must_change_password` unconditionally — and the scoped token lasts five minutes, carries **no `roles` or `perms` claims at all**, and answers **403** on a dashboard endpoint: authenticated, without authority (v11.19) |
| 2 | Change a role's permissions | **Refused for a system role.** ADMIN, CATALOG_MANAGER and ORDER_MANAGER are all system roles — "stripping `role:update` from ADMIN would leave nobody able to put it back" (v11.20) |
| 3 | Observe when a permission change takes effect | **At the next token refresh, not the next sign-in** (v11.20) |
| 4 | Create a product, publish it | → catalog-service. `products.unit_code` is **NOT NULL with an FK**, so the form needs `GET /api/v1/admin/units` (v11.21) |
| 5 | Upload an image | Accepted on **magic bytes, not the declared content type** — an HTML file named `.png` returns 400, because these are served from our own origin and would be stored XSS (v5.4) |
| 6 | Adjust stock | `POST /api/v1/admin/stock/adjust` takes a **signed delta plus a required reason**. Manual movements are **deliberately never deduplicated** — the idempotency index is partial, scoped to `reference_type = 'ORDER'` (v11.22) |
| 7 | Call an admin endpoint with an invalid body and no permission | **400, not 403** — validation runs before authorization, so the request schema is learnable without permission. Not a bypass: a valid body from the same account returns 403 and writes nothing (v11.19) |
| 8 | Present a customer token at a dashboard endpoint | **401.** It fails **signature verification before any claim is read**, the two key pairs being separate (TASK-047) |

## E2E-06 — Performance smoke (TASK-188)

**Preconditions:** P1, P2, and a catalogue large enough that a page is not the whole table.

| # | Measure | Expected observable result |
|---|---|---|
| 1 | Browse and search under modest concurrency | No 5xx. Latency recorded rather than asserted — a threshold invented before the first measurement is a number, not a requirement |
| 2 | Confirm caching actually helps | **Count requests, do not compare results** (v11.74). The hierarchy and catalogue caches have a **TTL that nothing asserted until TASK-160**: delete `.entryTtl(...)` and `defaultCacheConfig()` applies **no expiry at all**, nothing errors, and every cache test stays green |
| 3 | Checkout under concurrency | One order per `Idempotency-Key`; no oversell. **`reserved ≤ on_hand` is the backstop** |

**Known limit, stated before the run:** the single-node cluster is **4 CPU / ~5.3 GiB** and the
manifests request **~4.2 GiB**, so a cluster run executes a slice rather than the full stack
(v14.5). A load test on a node that is already at 84% of its memory requests measures the node,
not the application. **Compose on the same machine has the same ceiling**: thirteen JVMs together
took 74 seconds for the gateway's web context alone (v13.1).

## What is deliberately not scripted here

- **Anything needing the published Vietnam CSVs.** TASK-053's Stages B and C are blocked on a
  file that does not exist, and the development fixture's ward codes are invented. A scenario
  asserting a real ward code would be asserting fabricated data.
- **The eCheck PayPal variant**, which needs a funding instrument the sandbox does not reliably
  produce on demand. It is named in E2E-02 as not signed off rather than omitted silently.
- **Browser-rendered appearance.** jsdom has no concept of opacity, which is how fourteen
  invisible elements across nine pages survived four tasks (v11.58). That is a human check, and
  `docs/testing.md` says so.
