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
| `api-gateway` | Single entry point for both Angular apps. Routes requests, validates tokens, applies CORS and correlation IDs. | Own any business data, hold business logic, talk to a database, or handle transport concerns — **TLS, compression, static files, request size limits and rate limiting are NGINX's** (TASK-178). |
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

- **The stateful datastores run IN-CLUSTER, as StatefulSets** (Q-008, TASK-173). PostgreSQL,
  MongoDB, Kafka and the two Redis instances are deployed beside the services rather than consumed
  as managed services.

  Rationale: Q-008 asked the question and carried its own recommendation, and the task's own
  description says "decide … and justify the choice". A managed datastore per engine is five
  external dependencies and five bills for a system whose purpose is to demonstrate the
  decomposition; in-cluster keeps one `kubectl apply -k` as the whole deployment.

  **The cost is stated plainly rather than discovered later: no backups, no point-in-time
  recovery, no failover, and one replica each — so a node drain is an outage.** Anyone reading
  this as production-ready should stop here.

  **`redis-cache` is the one exception and the flags decide it**: it runs `--save ""`,
  `--appendonly no` and `allkeys-lru`, so it is a cache expected to lose everything and a
  PersistentVolumeClaim would imply a durability it has never had. `redis-state` runs
  `--appendonly yes` and **`noeviction`, which is load-bearing** — it must REFUSE a write under
  memory pressure rather than silently discard a cart, because a shopper who sees an error is
  recoverable and one whose cart quietly emptied is not.

  Reversal trigger: **each datastore becomes managed and the only change is the host in the
  ConfigMap** — which is exactly why every application reads its datastore host from there and
  never from a literal. That property is what keeps this decision cheap, and it was designed in
  from TASK-171 rather than retrofitted.

- **One node cannot hold the whole system, and that is a measured constraint rather than a
  defect** (TASK-174, TASK-177). The development cluster is **4 CPU and ~5.3 GiB**; the manifests
  request **~4.2 GiB**. A single-node verification therefore runs a slice, and a load test on a
  node already at 84% of its memory requests measures the node rather than the application.

  This follows from the resource policy rather than contradicting it: **requests everywhere,
  memory limits everywhere, and no CPU limits.** A memory limit stops one pod taking down a node
  and is what makes `-XX:MaxRAMPercentage` mean anything — eleven JVMs with no limit each sized a
  heap to 75% of the whole Docker VM and killed the engine four times (v13.4). A CPU limit causes
  CFS **throttling**, which produces latency spikes worse than the overcommit it prevents, **with
  no signal beyond being slow.**

  Accepted cost: the full stack is verified under Compose, and in Kubernetes a slice at a time.
  Reversal trigger for the CPU half: a noisy-neighbour problem traced to one workload.
- **NGINX serves the static apps and owns the edge; the gateway owns everything that has to
  understand the request** (TASK-178). The task names three possible roles and the answer
  differs for each, so they are answered separately rather than as one choice:

  | Role | Answer | Where it is |
  |---|---|---|
  | Serving the built Angular static files | **Yes** | one `nginxinc/nginx-unprivileged:1.29-alpine` image per app (TASK-165) |
  | Edge reverse proxy in front of the API gateway | **Yes — but never as a hop of its own** | the frontends' own server block under Compose; the Ingress controller in Kubernetes |
  | Kubernetes ingress controller | **Yes — ingress-nginx** | `ingressClassName: nginx` (TASK-175) |

  **There is deliberately no standalone edge-proxy container, and that is forced by a decision
  already taken.** Both production bundles are built with an EMPTY `apiBaseUrl` (v11.25), so the
  app calls `/api/v1/...` against **its own origin** — which means whatever serves the app must
  also answer `/api` on that origin. The thing already serving the app is NGINX. Adding a
  separate edge NGINX in front of it would make the chain browser → edge → web → gateway →
  service, where the edge's entire contribution is a `proxy_pass` the web tier already has.

  So the same concern is configured in two places and they do not overlap at runtime: under
  Compose the frontend's `location ^~ /api/` carries it, and in Kubernetes the Ingress's `/api`
  path rule takes precedence over its `/` rule, so the frontend's proxy is **never reached**.
  One image serves both. The duplication is real and deliberate, not an oversight.

  **The division of responsibility, and the rule that decides a new case:**

  | Concern | Owner | Why that side |
  |---|---|---|
  | TLS termination, HTTP→HTTPS | NGINX | One place holds the certificate. Terminating per service would mean mounting a key into eleven pods to protect traffic that never leaves the pod network. |
  | Static files, SPA history fallback | NGINX | A JVM serving `index.html` spends a request thread and heap on a file read. |
  | Compression | NGINX | Depends on bytes and `Accept-Encoding`, nothing else. |
  | Request size limits | NGINX **and** the service — not a duplicate; see below | |
  | Rate limiting on authentication endpoints | NGINX (TASK-180) | It must refuse **before** the request costs a thread; a limiter inside the thing being protected still pays for the attack. |
  | Routing a path to a service | Gateway | Routes change when services change, and `RouteCoverageTest` already guards that pairing. |
  | Token validation | Gateway | Two issuers, two key pairs, two account domains; selecting a decoder by route family is an application decision (TASK-047). |
  | CORS | Gateway | |
  | Stripping inbound `X-User-*` | Gateway | |
  | Correlation IDs | `common`, via the gateway | |

  **The deciding question for anything new: does this concern need to know what the request
  MEANS?** If the bytes, the headers and the socket are enough, it is NGINX's. If answering it
  requires knowing which service owns the path, which issuer signed the token, or what the
  business rule is, it is the gateway's.

  **Three near-duplicates, resolved explicitly, because a concern implemented twice is one that
  gets fixed in the wrong copy:**
  - **CORS belongs to the gateway alone.** The Ingress sets no `cors-allow-origin` annotation.
    In production both apps are same-origin and **no preflight is ever issued**; development is
    cross-origin and the gateway's `corsConfigurationSource` with `setAllowCredentials(true)` is
    what answers it. Two implementations would mean development exercises one and production the
    other — the configuration nobody runs being the one that matters.
  - **Identity-header stripping belongs to the gateway alone.** `IdentityHeaderStrippingFilter`
    removes any inbound `X-User-*`, and nothing downstream reads such a header anyway (v12.4).
    The edge is configured not to **invent** one, which is a different thing from stripping it.
  - **Body size is NOT a duplicate although both sides have a limit.** The Ingress's
    `proxy-body-size: 10m` refuses the bytes before a request thread is taken; catalog-service's
    multipart limit is what turns an oversized upload into a typed 400 with a code a client can
    act on. Different failure at a different cost, and both are wanted.

  **`/media` STAYS WITH catalog-service, which reverses what v5.4 intended for this task.** That
  entry reads "serving is temporarily done by catalog-service via a `WebMvcConfigurer`; TASK-178
  moves it to NGINX". It does not move, for two reasons that only became visible once Phase 17
  existed:
  - NGINX can serve `/media` from disk only with the media volume mounted into the **web tier**.
    Under Compose that is a shared named volume; in Kubernetes it needs **ReadWriteMany**, which
    the storage class here does not offer. v5.4's own reversal trigger for object storage was
    "catalog-service running more than one replica" — the same constraint from the other side.
  - It would give the write path and the read path **different owners across a shared mutable
    volume**, which is the coupling a service boundary exists to prevent. Upload validates by
    magic bytes and names the file itself (`UUID.randomUUID() + extension`,
    `ImageStorageService`); a second process serving that directory would depend on an invariant
    nothing enforces at the boundary between them.

  Nothing stored changes either way — `product_images.url` is relative by v5.4's design — so
  this stays cheap to reverse.

  **Writing it down found a defect, which is the usual yield here.** A media filename is a
  generated UUID, so a `/media/...` URL is **immutable by construction**: replacing an image
  produces a new UUID, never a new body at the old one. But `/media/` is proxied today with **no
  cache headers at all**, and the `^~` on that prefix deliberately stops the immutable-asset
  regex from matching it — it has to, because that regex ends in `try_files $uri =404` and would
  404 every product image (measured, v12.9). So every image on every page revalidates against
  catalog-service for ever. **TASK-179 adds the header**; it is configuration, which is that
  task, not this one.

  Accepted cost: `/media` is the one path where the JVM does work NGINX would do better — an
  image request occupies a Tomcat thread and a heap buffer in catalog-service. With the cache
  header above, a returning visitor pays it once per image.

  Reversal trigger: media traffic showing as a measurable share of catalog-service's thread pool
  or heap, or the move to object storage v5.4 already holds a trigger for — at which point
  `/media` points at that store and neither NGINX nor catalog-service serves the bytes.

- **The outbox relay claims whole aggregates, not rows** (TASK-216). Five services run an
  outbox relay off one shared `AbstractOutboxRelay`, and until this task its claim took **no
  lock of any kind** — `findByPublishedAtIsNullOrderByCreatedAtAsc(Limit)` — so two replicas
  both read the same unpublished rows and both published them. Ten of the eleven services
  therefore could not take a second replica, which is why TASK-176 put an HPA on
  `api-gateway` alone.

  **Duplicates are survivable and reordering is not.** All nine consumers are idempotent
  (TASK-149), and an out-of-order *older* event is a **different** event — so idempotency
  keyed on `eventId` accepts it and applies it late. A `PaymentSucceeded` arriving before the
  `OrderCreated` it belongs to is not a duplicate to discard; it is a state transition applied
  to an order that does not exist yet.

  **The task proposed `SELECT ... FOR UPDATE SKIP LOCKED` on the rows, and that is not
  sufficient** — recorded first as reasoning (v14.19) and since **measured against PostgreSQL
  17**. With the row-level form, replica A locks an aggregate's event at `t1` and replica B's
  very next claim is handed **that same aggregate's event at `t3`**. Both publish concurrently,
  and **a partition's order is the order of the `send()` calls**, so the newer event can reach
  the topic first. The `aggregateId` key puts them in one partition and does nothing about
  which arrives first. The guarantee recorded in v11.96 — one aggregate's events share a
  partition "by construction" — rests on a **single writer** appending in `created_at` order,
  and a row-level claim removes that without replacing what it gave.

  The measurement also **corrects v14.19's own walkthrough**, which tied the defect to the
  `BATCH = 50` boundary ("an event at position 5 and another at position 55"). It needs no
  batch boundary at all: one locked row and a batch of ten is enough, because the next row of
  the same aggregate is immediately behind it.

  **How an aggregate lock is built out of a row lock.** PostgreSQL has no "lock an aggregate",
  and `FOR UPDATE` is rejected outright alongside `GROUP BY` or `DISTINCT`, so the aggregate
  cannot be the unit of the query. The claim instead locks **exactly one row per aggregate** —
  its oldest unpublished one, isolated by a `NOT EXISTS` — and treats that row as the
  aggregate's claim token. Because the `NOT EXISTS` makes that row unique, a replica that
  cannot lock it **cannot see the aggregate at all**: there is no second candidate row to fall
  through to. `SKIP LOCKED` is what turns "another replica holds it" into "skip it" rather than
  "wait for it"; plain `FOR UPDATE` would make the second replica block, which works and scales
  to exactly one replica.

  **The comparison is on the row value `(created_at, id)`, which is load-bearing rather than
  tidiness.** Two events of one aggregate are written in a single transaction by
  `Instant.now()`, which is not guaranteed to advance between them. Under a `created_at`-only
  comparison **both tied rows qualify as the oldest**, both are returned, and `SKIP LOCKED`
  hands one to each of two replicas — reintroducing the exact defect. `(created_at, id)` is a
  total order because the id is a UUIDv7, which also means it recovers insertion order for the
  tied rows rather than merely disambiguating them.

  Each of the five services gains an additive partial index on
  `(aggregate_id, created_at, id) WHERE published_at IS NULL`; the existing `created_at` one is
  kept, since it still serves the claim's own `ORDER BY` and `LIMIT`. Additive, so by
  `deployment.md`'s own rule this is also a reversible deploy.

  Accepted cost: **a replica can idle while another works through one busy aggregate**, because
  an aggregate is never split across replicas. That is the trade this task is, and it is the
  right way round — the system has no throughput problem, and a reordered event is
  unrecoverable. A second, smaller cost: the claim is a native query rather than a derived
  method, because JPQL has no `FOR UPDATE SKIP LOCKED` and there is no portable equivalent.

  Reversal trigger: a **single aggregate** producing events faster than one replica can publish
  them. The answer then is not a row-level claim — it is fewer events per aggregate, or a
  partitioning of that aggregate. Going back to rows reopens the ordering hole.

  **A limitation this does NOT remove, recorded because it is adjacent and easy to mistake for
  a consequence of it.** The relay publishes in `created_at` order *among the rows it can see*,
  and `created_at` is stamped when the row is written, not when its transaction commits. So a
  long transaction that writes an event at `t5` and commits at `t20` has that event published
  **after** one written at `t10` by a transaction that committed at `t11`. For that to violate
  the per-aggregate guarantee, two concurrent transactions must write events for the **same**
  aggregate. This is **pre-existing** — it is a property of stamping `created_at` at write time
  and is identical under the single-writer design TASK-216 replaced — so it is a limitation of
  the outbox, not of the claim. Closing it would mean ordering on a commit-time sequence
  (`pg_current_xact_id`, or a sequence assigned at commit) rather than on `created_at`, which is
  a larger change than this task, and nothing observed so far calls for it.

- **An unreachable dependency is reported as 503 or 504, never as this service's own 500
  (TASK-218).**

  Measured first, decided after: api-gateway answered **`500 INTERNAL_ERROR`** for a downstream
  that was not running, because Spring wraps every outbound I/O failure in one
  `ResourceAccessException` and `GlobalExceptionHandler`'s catch-all claimed it. The envelope was
  right throughout — this was never a missing handler, it was the wrong one winning.

  **The distinction is retryability, not politeness.** 503 and 504 tell a caller the request may
  succeed later; 500 tells it the request will never succeed. With the local overlay's
  `maxSurge: 0` a service is briefly absent *by design* during a rolling update, so every
  in-flight request was being turned into a permanent error by a transient condition.

  So `handleUpstreamIo` matches `ResourceAccessException` and inspects the **cause**:

  | Cause | Answer | Why |
  |---|---|---|
  | `ConnectException`, `UnknownHostException`, `NoRouteToHostException` | **503 UPSTREAM_UNAVAILABLE** | Nothing accepted the connection, so nothing was carried out — a retry is safe |
  | `SocketTimeoutException` | **504 UPSTREAM_TIMEOUT** | The request WAS accepted and may already have been carried out |
  | anything else | **500 INTERNAL_ERROR**, unchanged | An unknown failure is not assumed retryable |

  **The 504 row is the one that earns its place.** Collapsing it into 503 would invite a caller to
  retry a write that had already happened — and `POST /orders` is the shape that proves the point,
  since its `Idempotency-Key` exists precisely because retries are expected. Payment is the same
  case from the other side: v11.82 records that a timed-out capture has an *unknown* outcome, not
  a failed one, which is why nothing retries it automatically and the webhook resolves it instead.

  **The message is fixed rather than taken from the exception.** `ex.getMessage()` reads `I/O
  error on POST request for "http://customer-auth-service:8091/..."`, so handing it to a client
  would publish the internal topology — the leak v11.63 removed from the 401 challenge, arriving
  by a different route. The URL goes to the log, with the correlation id.

  Accepted cost: **a read timeout and a refused connection are distinguishable only by cause**,
  and `ResourceAccessException` is also what a client-side SSL failure arrives as. Those fall to
  the catch-all deliberately, so a TLS misconfiguration still reads as a server fault — which it
  is. A second cost: this is in `common`, so it applies to all eleven services, not only the
  gateway. That is intended; every service makes outbound calls and none of them should blame
  itself for a dependency.

  Reversal trigger: a caller retrying a 503 in a way that causes harm — which would mean the
  cannot-connect classification is wrong somewhere, not that the split is. Diagnose which cause
  produced it before widening anything back to 500.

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

## Nothing is open

**Every Q- question is resolved** (TASK-189 checked this against `task_list.md` rather than
from memory). Q-001 reviews to catalog-service, Q-002 no service registry, Q-003 token
propagation, Q-004 a dedicated address-service, Q-005 catalog on PostgreSQL + JSONB, Q-006
Redis carts with PostgreSQL wishlists, Q-007 the PayPal sandbox and per-variant currency,
Q-008 in-cluster StatefulSets, Q-009 and Q-010 no jQuery or Bootstrap JS in either Angular app.

This heading used to read "Open, not decided here" and carried two parentheses pointing at
decisions "below" — which were **above** it, this being the end of the file. A section that
names no open question and misdirects the reader about the ones it closed is worse than no
section, so it states the answer instead.

What genuinely remains is not an architectural question:

- **TASK-053's Stages B and C** need the published Vietnam administrative CSVs. No decision
  causes a file to exist, and inventing the data would put fabricated codes in a reference
  table — worse than the block.
- **TASK-168's publish** needs one "Run workflow" decision from the repository owner, because
  publishing outside this repository is not ours to do.
