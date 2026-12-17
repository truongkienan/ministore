# MiniStore — Retrospective and Backlog

TASK-195. What was deferred, what the system cannot currently do, and what to do next — written
so that the next person does not re-derive any of it.

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-12-13 |
| Covers | TASK-195 — the project retrospective |
| Status | Phase 20's last task. **Phase 19's scenarios are written and not executed** — see "Known limitations" |

## 1. Deferred and rejected, with the trigger that would reverse each

### Services (TASK-003, Q-001)

The eleven-service list is final for the first build. No optional service was accepted.

| Candidate | Decision | What would reverse it |
|---|---|---|
| `review-service` | **Rejected** — reviews belong to catalog-service | Moderation becoming a workflow with its own operators and SLA |
| `search-service` | **Deferred** — PostgreSQL full-text with a GIN index | Relevance tuning, typo tolerance or facets becoming requirements, or the catalogue passing ~100k products |
| `shipping-service` | **Deferred** — order-service records `trackingNumber` and `carrier` directly | Real carrier APIs, rate shopping or label printing |
| `promotion-service` | **Deferred** — `orders.discount_amount` exists and nothing computes it | Coupon codes, campaigns or rule-based pricing |
| `configuration-service` | **Rejected** — profiles and env vars locally, ConfigMaps and Secrets in the cluster | — |

**One consequence is visible in the UI and was handled rather than hidden**: the cart template's
Coupon Code form, "Estimate shipping and tax" block and Delivery/Discount total lines had nothing
behind them, and all four were **removed**. Building that form would have decided an architectural
question from a frontend task — coupon codes are named as `promotion-service`'s own reversal
trigger.

### Features consciously left out

| Feature | Status | Why, and what it would take |
|---|---|---|
| **Product reviews** | **Specified, never built** | TASK-003 accepted them into catalog-service and TASK-006 specified `product_reviews`. **No migration creates it.** What exists is the consequence — `products.average_rating` and `review_count`, both reading 0. Found by TASK-190's audit, recorded rather than quietly deleted |
| **Email verification** | **Decided unbuilt** (TASK-192) | `email_verified` is set false at registration and **read nowhere**, so **a checkout gate on it today would refuse every customer** — not degrade. Needs a verification-token table, an endpoint, a template and a resend path |
| **Multi-key JWT verification** | **Not built** (TASK-192) | Nothing verifies against more than one key, so **rotating the customer key signs every shopper out** — that refresh token lives 30 days. This is the prerequisite for choosing any rotation cadence |
| **Retry topics** (TASK-203 stages 2–3) | **Deferred twice**, re-affirmed in v11.5 | Spring's retry-topic machinery would **supersede** the working stage 1+4 error handler, discarding the partition −1 resolution, the `.dlt` suffix, the non-retryable classification and the parking log — for a benefit confined to multi-minute outages on a single broker |
| **Object storage for media** | **Deferred** (v5.4) | `product_images.url` is relative, so nothing stored changes when it moves. Trigger: catalog-service running more than one replica, which needs a ReadWriteMany volume |
| **Environment promotion** | **Not implemented** (TASK-193) | One environment, one overlay. The things that would differ are already isolated in the overlay |

## 2. Known limitations

**These are facts about what was built, not a wish list.** Each is measured or probed unless it
says otherwise.

### Capacity and operations

- **One node cannot hold the whole system.** 4 CPU and ~5.3 GiB against ~4.2 GiB of requests, so a
  single-node cluster runs a slice. A load test on a node already at 84% of its memory requests
  measures the node, not the application.
- **The datastores are single-replica StatefulSets** with **no backups, no point-in-time recovery
  and no failover**, so a node drain is an outage. Accepted knowingly (Q-008) and stated plainly
  because anyone reading this as production-ready should stop there.
- **Kafka retention is 7 days, not the documented 30.** No `NewTopic` calls `.config(...)`, so the
  broker default applies — **a parked `.dlt` record is deleted after a week**, which is exactly the
  record TASK-152 made alertable. TASK-214 covers it and needs an explicit `--alter`, because a
  `NewTopic` config applies only at creation.
- **No image has been published.** The workflow is manual-trigger only and waits on one decision
  from the repository owner.

### Product and data

- **There is no expressible revenue figure.** Currency is a per-variant attribute (Q-007,
  TASK-196), a cart adopts its first item's and refuses mixed, and `orders.currency` inherits —
  so summing the orders table gives a number in no currency at all. The dashboard's chart is
  **counts** for that reason, and any revenue reporting has to be per-currency, which is an unasked
  product question.
- **A VND-priced catalogue cannot take PayPal.** Measured: VND returns 422
  `CURRENCY_NOT_SUPPORTED`, and the decimals rule fires first, so a VND cart reports
  `DECIMALS_NOT_SUPPORTED` and acting on that leads nowhere. Cash on Delivery is its only option —
  coherent, not a defect.
- **TASK-053's ward codes are invented.** Stages B and C need the published Vietnam
  administrative CSVs; the development fixture's four wards carry `type: "DEV-FIXTURE"`. **No
  decision causes a file to exist**, and inventing the data would put fabricated codes in a
  reference table.

### Verification

- **Phase 19's scenarios are written and not executed.** `docs/e2e-scenarios.md` specifies them
  deliberately before the runs, so a run cannot redefine success once its result is known.
  TASK-183 onward is what executes them.
- **The eCheck PayPal variant is not signed off**, and `PAYMENT.CAPTURE.REFUNDED`'s shape is the
  one thing in Phase 10 not measured against the sandbox.
- **Visual appearance is a human check.** jsdom has no concept of opacity, which is how fourteen
  invisible elements across nine pages survived four tasks.
- **Docker Desktop is unstable on the development machine.** The engine answered 500 repeatedly and
  a ghost `dockerInference` socket that Windows would not delete had to be moved aside. Several
  tasks therefore record "compiles, not executed" rather than claiming a run.

## 3. What to do next, in order

The order is dependency-driven, not preference.

**Step 1 was TASK-216 and it closed on 2026-12-13 (v14.20), so it is no longer listed.** **TASK-183 closed the same day** - E2E-01 runs end to end from `infra/e2e/`, which is why the range below starts at 184 rather than 183; the explanation lives here rather than in the row because `RetrospectiveTest` parses that table and reads any `TASK-nnn` in it as a step still to do. **TASK-181 has left the first row for the same reason** - its Docker Compose half is verified and only its Kubernetes half waits, behind TASK-177. It was not done as written: a row-level `SKIP LOCKED` does not preserve per-aggregate order, which was **measured** rather than argued, so the claim is aggregate-scoped instead. The HPA exclusion is lifted for catalog-service and order-service, and **`deployment.md`'s expand/contract rule is now load-bearing for those two** - exactly what that row predicted. A finished step is removed rather than struck through, because this list is parsed by `RetrospectiveTest` and a row that names a done task is the failure that guard exists to catch.

| # | Next step | Why first |
|---|---|---|
| 1 | **An ingress controller for the local cluster** | The manifests ran on a real cluster on 2026-12-17 (Change Log v14.29): all 19 pods reached Ready, and **three cluster-only defects were found and fixed by applying them** — Kafka deadlocking on its own not-yet-published DNS name, a cluster with no administrator and no way to make one, and a rollout that deadlocks on the default surge. The node **fits the stack at rest and cannot sustain it**, which is a capacity fact rather than a manifest fault. What is left needs no code: this cluster ships **no ingress controller**, so both Ingress objects apply cleanly and route nothing, and the Compose-versus-Ingress comparison cannot start until one is installed |
| 2 | **A publicly reachable URL, for the PayPal webhook** | The PayPal **capture** path closed on 2026-12-17 (Change Log v14.36): a payment ran end to end, `CAPTURED settled=true`, and `order_status_history` shows `PENDING -> PAID -> CONFIRMED`. What is left is narrower and is a **different blocker in kind**: `PAYPAL_WEBHOOK_ID` is blank because registering a listener needs a URL PayPal can reach, so the order arrived at PAID through the capture RESPONSE where the expected result names the webhook. **Nothing in the code is waiting** — the verifier already refuses every unsigned webhook, which is the correct state for an endpoint that moves money and cannot prove who is calling |
| 3 | **TASK-168 — publish the images** | The scheme, the workflow and its guard are done; **nothing has ever been pushed**, and `docs/docker.md` says so in those words so it cannot be read as describing images that exist. It is `workflow_dispatch`-only on purpose, because an `on: push` here would publish thirteen images with nobody deciding to and **would read as an ordinary CI improvement in review**. Double-blocked since 2026-12-15: it needs the owner's go-ahead AND it runs on GitHub's runners, which are currently refusing jobs |
| 4 | **TASK-053 — the real Vietnam administrative dataset** | The longest-standing block in the project and the only one that is purely physical: Stage A is done, Stages B and C need the **published CSVs**. A development fixture stands in at `infra/postgres/dev-seed/01-address-hierarchy-dev.sql` and **its four ward codes are INVENTED** (v9.6), so they must never be read as reference data |
| 5 | **Multi-key JWT verification keyed on `kid`** | Required before any key rotation can be scheduled. Until it exists, a cadence is a number nobody could follow |
| 6 | **Decide `product_reviews`: build it or remove it from the ownership map** | A specified table that does not exist is a trap for anyone comparing the map against a live database |

## 4. What this project got right, and what it cost

Worth recording because both are reusable.

**The highest-yield habit was turning each fix into a guard.** The `RouteCoverageTest` family —
now around twenty invariant tests in `common` — exists because no test inside a service can see
that another service is missing half its outbox, that a route was never declared, or that a
consumer has no dead-letter topic. **Three services were unrouted at the gateway** and each was
found this way rather than by a failing build.

**A systematic check beat reading every time it was tried.** Twenty-one missing Kubernetes
variables where reading found one; two undocumented tables in a 1,500-line document; eleven
services' port table missing every service. **The fix closes instances; the test closes the
class.**

**The break probe earned its keep, and repeatedly by coming back UNCAUGHT.** A probe that changes
nothing is the only way to discover a guard that was never checking. That found a redundant
comment-stripping branch, an ordering assertion that asserted nothing, a character class blind to
newlines, and a signature pattern blind to qualified type names — **four guards that passed for
every possible input.**

**What it cost: the documents drifted faster than the code.** Four of them described finished work
as pending, and `api-design.md` sat as an 8-line placeholder for ten phases. The code was guarded;
the prose was not, until Phase 20 guarded it too. **A document nobody can trust is worse than no
document, because somebody acts on it.**
