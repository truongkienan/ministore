# MiniStore — Architecture
| Field | Value |
|---|---|
| Version | v1.3 |
| Created | 2026-09-19 |
| Updated | 2026-09-29 |
| Covers | TASK-002 decomposition; decisions from TASK-003, 005, 007, 019, 033, 051, 196 |

## Services

Baseline decomposition, finalized per TASK-002; amended by TASK-005 (address-service).

| Service | Responsibility | Explicitly does NOT |
|---|---|---|
| `api-gateway` | Single entry point for both Angular apps. Routes requests, validates tokens, applies CORS, rate limiting, and correlation IDs. | Own any business data, hold business logic, or talk to a database. |
| `customer-auth-service` | Storefront account credentials: registration, login/logout, password hashing, JWT issuance and refresh. | Store profile or address data. Issue any token accepted by the dashboard. |
| `internal-identity-service` | Employee accounts, roles, permissions, role assignment, RBAC enforcement data. Issues dashboard tokens only. | Share tables, users, or token audience with customer accounts. |
| `customer-service` | Customer profile and customer addresses. References the administrative hierarchy by ID but does not own it. | Authenticate anyone, store credentials, or own the address hierarchy. |
| `address-service` | Administrative reference hierarchy: countries, provinces, wards. Read-mostly, exposed read-only to other services. | Store any customer-specific address. Own `customer_addresses`. |
| `catalog-service` | Categories, products, variants, images, units. Source of truth for product identity and price. | Track stock levels or reservations. |
| `inventory-service` | Stock per product and warehouse, reservations, inventory transactions. | Know prices or product descriptions. |
| `cart-service` | Active carts and wishlists, for both logged-in and guest shoppers. | Create orders or take payment. |
| `order-service` | Order creation, line items, status history, and checkout orchestration. Snapshots product name, price, and address text at order time. | Charge anything, or mutate catalog/inventory data directly. |
| `payment-service` | PayPal and COD payments, payment records, transaction history, provider webhooks. | Change order status directly — it emits events and lets order-service decide. |
| `notification-service` | Customer-facing email and in-app notifications. Pure event consumer. | Trigger or alter any business process. |

## Decisions recorded here

- **Customer credentials stay separate from customer profile** (TASK-002).
  `customer-auth-service` owns credentials; `customer-service` owns profile and addresses.
  Rationale: credentials are a distinct security surface — written rarely, read on every
  login — and benefit from independent auditing and rotation. The requirement for two
  separate account domains is satisfied independently, by `internal-identity-service`.
  Reversal trigger: if these two never deploy independently in practice, merge them.

- **A dedicated `address-service` owns the administrative hierarchy** (Q-004, TASK-005;
  confirmed by TASK-051). Chosen over folding it into `customer-service` so that shipping or
  order flows can consume it independently later. Accepted cost:
  `customer_addresses.ward_code` is a cross-service reference with no database-level foreign
  key; validity is enforced by calling `address-service` on write. Baseline service count is
  therefore eleven, not ten.

  TASK-051's own description recommended the opposite — keeping the hierarchy inside
  `customer-service` while it has one consumer. That recommendation predates TASK-005 and is
  superseded. It was re-examined when Phase 5 began, with no code written for either service,
  so reversing was still free; the decision stands because nothing has changed since it was
  made.

  Reversal trigger: reaching the end of Phase 9 with `customer-service` still the only
  consumer. At that point the independence being paid for has not materialised, and the four
  tables should move into `customer-service` where a real foreign key can enforce what a REST
  call currently validates.

- **Carts and wishlists use different stores** (Q-006, TASK-005). `cart-service` keeps carts
  in Redis with TTL and wishlists in PostgreSQL. Carts are high-write and disposable;
  wishlists are long-lived and must never expire. Two connection pools in one service is the
  accepted cost.

- **Tokens are validated twice — at the gateway and again in each service** (TASK-007). The
  gateway rejects bad tokens early and strips forged identity headers; every service then
  verifies the signature independently and checks the permission its endpoint requires.
  Network position is not authentication: a call arriving directly, bypassing the gateway,
  must still fail. Validating against a cached public key costs microseconds and no network
  call, so the duplication is cheap.

- **The two account domains use separate signing key pairs** (TASK-007), not merely different
  audience claims. A customer token presented to a dashboard endpoint fails signature
  verification before any claim is read, so the separation is enforced by cryptography rather
  than by remembering to check.

- **Service-to-service calls propagate the user's token for user-initiated work, and use a
  dedicated service token for event-driven and background work** (Q-003, TASK-007). The audit
  trail always names either a person or a service, never nothing. Unblocks TASK-048.

- **Price carries its own currency; a cart holds exactly one** (TASK-196). Each variant stores
  `currency` alongside `price`, so the dashboard can price one product in VND and another in
  USD. A cart adopts the currency of its first item and refuses any variant priced differently.

  The alternative — converting at checkout — would require an `exchange_rates` table, a rate
  source, a policy for which rate applies at which moment, and the rate snapshotted onto every
  order so past invoices stay reproducible. None of that is needed, because **no conversion ever
  happens.** PayPal settles one currency per transaction, so a mixed cart could never have
  become a single payment regardless.

  Accepted cost: a customer wanting products from two currency groups must place two orders.
  Reversal trigger: that becoming a common complaint, or a market requiring true multi-currency
  checkout.

- **A currency is payable only if the PayPal account settles it, and the set is MEASURED
  configuration rather than an assumption** (TASK-104). `ministore.paypal.supported-currencies`
  defaults to `USD,EUR`, which is what the sandbox account registered under Q-007 actually
  accepted when asked:

  | Currency | Amount | PayPal's answer |
  |---|---|---|
  | USD | 125.50 | 201 `CREATED` |
  | EUR | 125.50 | 201 `CREATED` |
  | VND | 125 | 422 `CURRENCY_NOT_SUPPORTED` |
  | VND | 125.50 | 422 `DECIMALS_NOT_SUPPORTED` |

  **This closes the half of Q-007 that was not the credentials** — `docs/README.md` line 89 had
  flagged "which currencies will that PayPal account actually settle" as open since TASK-196
  answered the rest.

  **VND IS NOT PAYABLE, AND THE ERROR THAT ARRIVES FIRST IS THE WRONG ONE.** The decision above
  lets the dashboard price a variant in VND, and the dev catalogue's one product is
  `125.5000` VND — so the natural first PayPal payment in this project is one PayPal refuses.
  It refuses with `DECIMALS_NOT_SUPPORTED`, because the decimal rule is validated before the
  currency rule, and that message is true of VND in general (no minor unit) while being the
  wrong diagnosis here. Acting on it means rounding to `125` and only then meeting
  `CURRENCY_NOT_SUPPORTED` underneath. `PayPalProperties.isSettleable` is therefore asked
  BEFORE the call, so the refusal can name the real problem.

  Configuration rather than a constant because the set belongs to whichever account the
  credentials identify: a live account, or a different sandbox, settles a different set, and
  nothing in the code should assume this one. An absent or unknown currency is NOT settleable —
  defaulting the other way would hand the question back to PayPal and reproduce the misleading
  error.

  Accepted cost: **a VND-priced catalogue cannot take PayPal at all**, so either the catalogue
  prices in USD or EUR, or PayPal is unavailable for those products and Cash on Delivery
  (TASK-103) is the only option — which is a coherent position for a Vietnamese storefront and
  is not a defect. Nothing in the repository prices anything today: the one VND product exists
  only in a developer's local database as a probe artifact, so no seed data needed changing.
  Reversal trigger: PayPal adding VND settlement, or the account being replaced by one that
  settles it — in which case the override is one environment variable and this table is what
  tells you to re-measure rather than trust it.

- **PayPal calls time out at 10 seconds and are never retried automatically** (TASK-108).
  `ministore.paypal.timeout`, applied to all three PayPal clients through one request factory.

  **There was no timeout at all before this task.** `RestClient.builder()` with no request
  factory has no read timeout, so a PayPal connection that accepts and then says nothing holds
  the calling thread indefinitely. Tomcat's pool is finite, so enough hung checkouts take down
  every endpoint in payment-service — and the symptom is a dead service with nothing in the
  logs, because from its point of view nothing has failed yet.

  **No automatic retry, and that is the decision rather than an omission.** The three calls
  divide cleanly:

  | call | safe to retry? | why |
  |---|---|---|
  | token | yes | pure read, and the cache means it happens rarely |
  | create order | yes | `PayPal-Request-Id` makes PayPal return the first order |
  | **capture** | **yes, but** | `PayPal-Request-Id` dedupes it, so money cannot move twice |

  All three are technically safe, and a retry loop is still not added. A timeout on a capture
  means the outcome is *unknown*, not failed: PayPal may have taken the money and lost the
  response. Retrying inside the request makes the shopper wait twice as long to be told
  something that is still uncertain, and the thing that actually resolves it already exists —
  **TASK-106's webhook**, which arrives regardless of what happened to our HTTP response. So a
  timed-out capture surfaces as a 503, the payment stays AUTHORIZED, and the webhook settles it.

  Accepted cost: a shopper whose capture times out sees an error for a payment that may have
  succeeded, and learns the truth when the order updates. Reversal trigger: webhook delivery
  proving unreliable in practice, or a measured rate of timeouts high enough that one in-request
  retry would visibly help — at which point the retry goes on `create` first, where the outcome
  is not money.

- **Monorepo: one repository holds every service, both Angular apps, and the documentation**
  (TASK-019). Fourteen repositories would mean fourteen clones and a coordinated pair of pull
  requests for every cross-service change — and in early development nearly every change is
  cross-service. Adding `currency` to `ProductCreated` touched the producer and its consumer at
  once; in a monorepo that is one branch and one review, and the two cannot merge out of step.

  Multi-repo solves an organisational problem — independent team ownership, per-service access
  control, independent deploy cadence — that does not exist with one developer. The design
  documents also describe all eleven services at once, so in a split they would belong to none
  of them.

  Accepted cost: no per-service access control, and the clone grows with everything. Reversal
  trigger: separate teams owning separate services, or a service needing an independent release
  cadence. `git filter-repo` extracts a folder with its history if that day comes, which is far
  easier than merging fourteen repositories back together.

- **No service registry and no config server** (Q-002, TASK-033). Services find each other
  through platform DNS: Docker Compose DNS locally, Kubernetes DNS in production. Configuration
  arrives as environment variables, sourced from `infra/.env` locally and from ConfigMaps and
  Secrets in the cluster.

  This is not a deferral — it is what the stack already does. Every internal address in
  `docker-compose.yml` resolves by service name today, with nothing registering anywhere, and
  `configuration.md` already fixes environment variables as the configuration mechanism.

  Eureka would add a twelfth service to run, secure, and keep available in order to solve a
  problem the platform solves for free; behind a Kubernetes Service, `kube-proxy` already load
  balances across pods. Spring Cloud Config would make every service depend on a config server
  being reachable at startup — trading a simple failure for a correlated one.

  Accepted cost: no client-side load balancing, no registry UI showing what is up, and no
  refresh-configuration-without-restart. Reversal triggers: needing per-request load-balancing
  policy that `kube-proxy` cannot express, running services outside Kubernetes where no DNS is
  provided, or configuration changes becoming frequent enough that restarting to pick them up
  is genuinely disruptive.
  
    One visible side effect: `spring-cloud-commons` arrives with the gateway starter and
  contributes a `discoveryComposite` health component that reports
  `"Discovery Client not initialized"`. The gateway's overall status is still `UP`. This is
  expected and not a fault — it is an empty slot for a discovery implementation that, by this
  decision, will stay empty.

- **The Angular client keeps shared state in services with signals — not RxJS Subjects, and
  not NgRx** (TASK-133). The task description framed this as a choice between "plain services
  with RxJS subjects and NgRx", recommending the former. Neither describes what was built, and
  the third option is the one that fits: Angular 22 is signal-first, so the client has **no
  `Subject` or `BehaviorSubject` anywhere** and signals in eleven non-spec files, with reads
  going through `httpResource`.

  **The shared state is three things**, which is why the question is smaller than it looks.
  `SessionStore` holds the access token in a signal and the refresh token in `localStorage`;
  `CartService` holds the cart so the header badge can show a count; `WishlistService` holds
  the saved items. Everything else is per-page and lives in that page's own signals, because
  nothing else needs it.

  Rationale against NgRx: actions, reducers, effects and selectors for three slices is
  ceremony without a payer, and the glitch-free derived values that selectors exist to provide
  are what `computed` already is. Rationale against Subjects: a `BehaviorSubject` in a template
  needs a pipe or a manual subscription, and keeping `OnPush` correct becomes the author's
  problem — a signal is read by change detection directly.

  Accepted cost, and it is real: there is no single serialisable store to inspect, rehydrate or
  time-travel, and no middleware seam that sees every mutation. Coordination between services is
  by direct call rather than dispatched event — `WishlistService.moveToCart` re-reads the cart
  itself, because move-to-cart returns the wishlist — so **a new consumer of a shared value must
  be wired explicitly, and nothing fails when it is not**. Change Log v11.36 records that exact
  hazard: a badge that goes stale on every page but the one that was tested.

  Reversal triggers: shared state growing past a handful of slices; more than two writers to one
  slice; or needing to replay state transitions to diagnose a defect, which is the one thing a
  store gives that signals do not.

- **The API gateway is a router, not an authentication boundary** (TASK-161, confirming
  Q-003 and TASK-007). Every service is a resource server in its own right and validates
  the bearer token itself, so a request arriving straight at a service port is refused for
  exactly the same reasons a routed one is. Nothing downstream is granted anything by the
  fact that a request came through the gateway.

  Rationale: the alternative — the gateway authenticating once and asserting identity to
  the services behind it — makes every service's security depend on being unreachable, and
  "unreachable" is a deployment property that is true in a cluster and false on a developer
  machine. It also makes the service-to-service calls of TASK-097's saga a special case,
  since those originate inside the mesh and never pass the edge at all.

  **What the gateway uniquely contributes, and therefore what a direct call does bypass:**
  CORS (including the `X-Cart-Token` exposure TASK-088 needs), route exposure — `/actuator/**`
  is `permitAll()` in all eleven services and the gateway routes none of it — and
  `IdentityHeaderStrippingFilter`, which makes inbound `X-User-*` headers invisible
  downstream. Only the last is a security property, and **it is load-bearing only if a
  service reads such a header**: the filter is a `@Component` in the gateway, so a request
  that never reaches the gateway is never stripped. No service reads one today, and
  `GatewayBypassTest` in `common` now enforces that, because the filter's presence is
  precisely what makes the habit easy to stop checking.

  Accepted cost: a caller already inside the network can reach any service's
  `/actuator/health` directly, and can reach its API with a valid token without passing the
  gateway — so gateway-level CORS, and any future edge rate limiting, do not apply to such
  a caller. Restricting who can dial a service port is Phase 17's NetworkPolicy (Q-008,
  TASK-173), not a test in this repository: a test asserting that port 8094 refuses
  connections would be asserting the developer machine's firewall.

  Reversal trigger: the first time a service genuinely needs to know that a request came
  through the gateway — per-service rate limiting, or any gateway-issued assertion — the
  mechanism has to be one a direct caller cannot forge (mTLS, or a signed gateway header),
  and the `X-User-*` strip must move into `common` so that it runs in every service rather
  than only at the edge.

- **One image shape for all eleven services, built from the module it lives in** (TASK-164).
  A multi-stage Dockerfile per service: `maven:3.9.16-eclipse-temurin-17` to build, then
  `eclipse-temurin:17-jre-alpine` to run as a non-root numeric UID with container-aware heap
  sizing. The eleven files differ only in the module path and the ports, and
  `DockerfileConsistencyTest` fails if they drift.

  Rationale, decision by decision, because each alternative fails quietly rather than loudly:

  **`-pl <module> -am`, not the whole reactor.** Also-make builds the parent, `contracts`,
  `common` and the one service — four modules of fourteen. Building everything in each of
  eleven images multiplies the slowest step by eleven for no benefit, and this is already
  the project's own convention in CLAUDE.md's Local commands table.

  **Maven pinned to 3.9.16, matching `.mvn/wrapper`.** `maven:3.9` floats, so an image would
  silently build with a different Maven than CI and a developer machine. Using `./mvnw`
  instead would honour the pin and re-download the distribution on every build for the same
  result.

  **`-DskipTests`.** The suite needs PostgreSQL, Redis, Kafka and MongoDB through
  Testcontainers, which would mean a Docker daemon inside the build. CI runs it in its own
  job (TASK-163) where those containers exist. An image build that cannot run the tests
  should not appear to.

  **A JRE, not a JDK, and alpine.** No compiler in production. Alpine matches the house style
  — `infra/docker-compose.yml` pins `postgres:17-alpine` and `redis:8-alpine` — and is pinned
  by tag for the same reason every image there is. Accepted cost: musl rather than glibc, so a
  native library with a glibc assumption would fail at runtime rather than at build time.
  Reversal trigger: any native dependency, or a JVM crash that differs between alpine and
  jammy; `eclipse-temurin:17-jre-jammy` is the swap.

  **A numeric UID, 10001, not just a name.** Phase 17's `runAsNonRoot` checks the UID and
  will not resolve a name out of the image.

  **`-XX:MaxRAMPercentage=75.0`.** `UseContainerSupport` is already the default in 17, so the
  JVM reads the cgroup limit rather than the host's RAM. What it does not do by default is
  leave room outside the heap: the default 25% heaps 256 MB in a 1 GB container and spends
  its life in GC. Nothing fails — it is merely slow, which is the hardest kind of defect to
  attribute. `-XX:+ExitOnOutOfMemoryError` so an orchestrator restarts a process that can no
  longer make progress, instead of one thread dying while the service stays "up" and fails
  every request.

  **`ENTRYPOINT ["sh", "-c", "exec java ..."]`.** Shell form so `$JAVA_OPTS` expands, and
  `exec` so java becomes PID 1 and receives SIGTERM directly. Without `exec` the shell is
  PID 1, swallows the signal, and the container is SIGKILLed after the grace period.
  Measured on api-gateway: `docker stop` returns in **1s** and the log reads "Commencing
  graceful shutdown" then "Graceful shutdown complete".

  **A `.dockerignore`, which is not optional at this size.** Docker sends the entire build
  context to the daemon before the build starts, once per image. Measured before the file
  existed: **1.9 GB**, of which `services/*/target` was 1.1 GB against **4.3 MB** of actual
  Java source, plus 589 MB of `node_modules`, 145 MB of `frontend/` that no backend image
  needs, and 29 MB of `.git`. With the file, **4.0 MB** — and eleven builds each pay it. The
  build works either way, which is precisely why the cost is invisible. It is a deny-list
  rather than an allow-list on purpose: `*` plus `!pom.xml` is tighter and silently omits a
  new module's sources the day someone adds one.

  **Secrets are mounted, never baked.** `infra/.env` and `infra/keys/` are excluded by the
  `.dockerignore` as well as by `.gitignore`, because git-ignoring a file does not stop a
  build context from copying it. api-gateway was verified by mounting its public key
  read-only at runtime and passing the path by environment variable — which is how it should
  work in a cluster too (rule 6).

  Accepted cost of the whole shape: eleven near-identical files rather than one
  parameterised build. The task asks for a Dockerfile per service, and a single shared one
  would need a build argument that nothing checks — so the duplication is real and
  `DockerfileConsistencyTest` is what makes it safe, the same trade `ServicePortTest` already
  makes for ports.

- **The full stack is two Compose files, and configuration is split by who owns it**
  (TASK-166). `infra/docker-compose.yml` keeps the datastores; `infra/docker-compose.app.yml`
  adds the eleven services and the two frontends. They are used together:
  `docker compose -f docker-compose.yml -f docker-compose.app.yml up -d --build`.

  Rationale: `docker-compose.yml` alone is the development loop `start-all.sh` has used since
  Phase 0 — datastores in containers, services on the host from `spring-boot:run`, which is what
  makes a code change visible in seconds. **Folding the services into that file would mean
  `docker compose up` starts a second copy of every service on the same ports as the host
  ones** — a port clash on a good day, and two writers against one database on a bad one. Two
  files cannot collide, and the development file stays the shorter thing a newcomer reads first.

  **Configuration is split by ownership, which is the part worth keeping:**
  - **Topology lives in the file, committed.** Hostnames are Compose service names, and those
    are facts about the file rather than about anybody's machine.
  - **Secrets and tuning come from `infra/.env` via `env_file`**, which stays git-ignored and
    uncommitted. Nothing secret appears in either Compose file (rule 6).

  `env_file` is read *before* `environment`, so the explicit topology below wins over the same
  key in `.env`. That is what lets a developer keep a localhost-shaped `.env` — the one
  `start-all.sh` needs — and still run the containerised stack from it unchanged. Without that
  ordering the two modes would need two env files kept in step by hand, which is the thing most
  likely to drift.

  **Signing keys are bind-mounted read-only, never copied into an image.** A key in a layer is
  in the registry and in `docker history` forever; read-only because nothing in a service has
  any business writing its own key.

  **Three values are correct on a developer machine and wrong inside the network**, and each one
  fails quietly:
  - `KAFKA_BOOTSTRAP_SERVERS` must be **`kafka:29092`**, the INTERNAL listener. The broker
    advertises `EXTERNAL://localhost:9092`, so a client bootstrapping on `kafka:9092`
    **connects**, is handed metadata pointing at `localhost:9092`, and then cannot reach the
    broker from inside its own container. The connection succeeds and every produce and consume
    fails — the worst shape available, because the bootstrap is the step an operator tests.
  - A redis-state client needs port **6379**, not 6380. The mapping is `6380:6379`, so 6380 is
    the host port. `.env.example` documents 6380 because that is right for a service on the
    host: **the same value is correct in one place and wrong in the other**, which is exactly
    why it gets copied across.
  - The frontends build from **`../frontend/<app>`**, not `..`. The repository-root
    `.dockerignore` excludes `frontend/`, so a root-context build fails having transferred 2 B.

  **This task also had to change code**, which is worth recording because no amount of Compose
  could have fixed it: cart-service's and order-service's gRPC targets read
  `static://localhost:${..._GRPC_PORT}` — **the host was hard-coded and only the port was
  configurable**, so a containerised cart-service dialled its own container. It is
  `static://${CATALOG_GRPC_HOST:localhost}:${CATALOG_GRPC_PORT:9094}` now, with the default
  preserving the existing local behaviour exactly. The port guards could not see it:
  `ServicePortTest` and `DockerfileConsistencyTest` check that the right port is declared
  everywhere, **never that the host is reachable**. catalog-service's own yaml predicted this
  shape for Kafka — "it would have failed in Phase 17, where Kafka is a service name and not
  localhost" — and it was the gRPC target that carried it.

  Accepted cost: an operator must remember both `-f` flags, and a stale image is served silently
  without `--build`. `ComposeTopologyTest` guards the file's properties but cannot guard the
  command line; the command is written at the top of the app file and in `docs/testing.md`.

  Reversal trigger: if TASK-167's health checks and ordering, or Phase 17's Kubernetes work,
  make the development file's host-services mode redundant, the two can merge — at which point
  the port-clash objection disappears because nothing would be running on the host.

## Optional services — decision record (TASK-003)

One record per candidate service, resolving Q-001. **The eleven-service list above is final for
the first build.** No optional service is accepted.

| Service | Decision | Reason | What would reverse it |
|---|---|---|---|
| `review-service` | **Rejected** | Reviews are in scope as a functional requirement, but they are owned by `catalog-service`. A review is never shown apart from the product it describes, and a twelfth service for one table is not justified. | Moderation becoming a workflow with its own operators and SLA, or review writes dominating catalog load. |
| `search-service` | **Deferred** | PostgreSQL full-text search via `products.search_vector` with a GIN index, already specified in TASK-006. Elasticsearch would add a datastore, a sync pipeline, and a new failure mode for a catalogue measured in hundreds of products. | Relevance tuning, typo tolerance, or faceted filtering becoming real requirements — or the catalogue passing roughly 100k products. |
| `shipping-service` | **Deferred** | No carrier integration is required. `order-service` records `trackingNumber` and `carrier` directly, and `OrderShipped` already carries both. | Real carrier APIs, rate shopping, or label printing entering scope. |
| `promotion-service` | **Deferred** | `orders.discount_amount` exists so the column need not be added later, but nothing computes it yet. No promotion mechanism is in the requirements. | Coupon codes, campaigns, or rule-based pricing being required. |
| `configuration-service` | **Rejected** | Spring profiles with environment variables locally, Kubernetes ConfigMaps and Secrets in production. Spring Cloud Config would be a service to run, secure, and keep available purely to serve values the platform already supplies. | TASK-033 (blocked on Q-002) formally records the discovery and configuration decision and may revisit this. |

**Rejected** means the capability lives elsewhere or is not needed at all. **Deferred** means
the requirement is real but not yet in scope, and the reversal trigger is written down so the
decision can be revisited on evidence rather than on instinct.

### Consequence — reviews belong to catalog-service

Accepting reviews without a dedicated service means `catalog-service` gains a `product_reviews`
table, plus denormalized `average_rating` and `review_count` on `products` so that listing pages
never join to compute a star rating. Both are specified in `database-design.md` and recorded in
the Change Log against TASK-006.

## Open, not decided here

*(Optional services were decided by TASK-003 — see the decision record below.)*
*(Token validation placement was resolved by TASK-007 — see the decision below.)*
