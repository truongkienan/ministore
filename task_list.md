# MiniStore — Task List

> **Source of truth for task tracking.** Derived from `implementation_plan.md`.
> **APPEND-ONLY FILE** (per `CLAUDE.md`): never overwrite, never delete, never rewrite an existing task.
> Check `CLAUDE.md` before starting any task to confirm the working agreement is being followed.
> To change a task, append a `CLARIFICATION` / `UPDATE` entry in the "Change Log" section at the
> bottom and reference the original Task ID. New tasks continue from the highest existing ID.

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-15 |
| Tasks in this version | TASK-001 to TASK-195 |
| Phases covered | Phase 0 to Phase 20 |

## Status Legend

| Marker | Meaning |
|---|---|
| Not started | Not yet begun |
| In progress | Currently being implemented |
| Done | Completed and verified |
| Blocked | Waiting on a decision or an answer (see Open Questions) |
| Deferred | Consciously postponed; reason recorded in the Change Log |

**Task ID format:** `TASK-NNN` — stable forever. IDs are never reused or renumbered.

## Phase Index

| Phase | Name | Task range | Depends on |
|---|---|---|---|
| 0 | Requirements and Architecture | TASK-001 - TASK-011 | - |
| 1 | Development Environment | TASK-012 - TASK-018 | - |
| 2 | Project Structure and Repository | TASK-019 - TASK-025 | Phase 0, 1 |
| 3 | Infrastructure (local) | TASK-026 - TASK-035 | Phase 2 |
| 4 | Authentication and Authorization | TASK-036 - TASK-050 | Phase 3 |
| 5 | Address Management | TASK-051 - TASK-057 | Phase 3 |
| 6 | Catalog | TASK-058 - TASK-070 | Phase 3, 4 |
| 7 | Inventory | TASK-071 - TASK-078 | Phase 6 |
| 8 | Customer and Cart | TASK-079 - TASK-088 | Phase 4, 5, 6 |
| 9 | Order | TASK-089 - TASK-100 | Phase 7, 8 |
| 10 | Payment | TASK-101 - TASK-109 | Phase 9 |
| 11 | Notification | TASK-110 - TASK-116 | Phase 9, 10 |
| 12 | Angular Client | TASK-117 - TASK-133 | Phase 4, 6, 8, 9, 10 |
| 13 | Angular Dashboard | TASK-134 - TASK-146 | Phase 4, 6, 7, 9 |
| 14 | Kafka / Event-Driven Hardening | TASK-147 - TASK-154 | Phase 6 - 11 |
| 15 | Testing | TASK-155 - TASK-163 | Phase 4 - 11 |
| 16 | Docker | TASK-164 - TASK-169 | Phase 12, 13 |
| 17 | Kubernetes | TASK-170 - TASK-177 | Phase 16 |
| 18 | NGINX | TASK-178 - TASK-181 | Phase 16 |
| 19 | End-to-End / System Testing | TASK-182 - TASK-188 | Phase 17, 18 |
| 20 | Final Review and Documentation | TASK-189 - TASK-195 | Phase 19 |

**Why this ordering:** infrastructure and identity come before any business service, because every
service needs a running datastore and token validation. Address data precedes Customer because
customer addresses reference the administrative hierarchy. Catalog precedes Inventory (inventory
rows are created from product events), Inventory precedes Order (stock reservation happens during
checkout), and Order precedes Payment (a payment always belongs to an order). Frontend work follows
the APIs it consumes. Docker / Kubernetes / NGINX come last because they package software that must
already run correctly on the local machine.

---

## Phase 0 — Requirements and Architecture

**Objective:** produce every architectural decision in writing before any code is written.
**Expected outcome:** a `docs/` folder that fully answers what services exist, what data each owns,
how they communicate, and how they are secured.

- **TASK-001 — Inspect templates and existing planning files**
  - Description: read `implementation_plan.md`, `task_list.md`, `RULE.md`; inspect `template/client/vegefoods_template` (static Bootstrap 4 + jQuery theme; pages: index, shop, product-single, cart, checkout, wishlist, about, blog, blog-single, contact) and `template/dashboard/startbootstrap-sb-admin-gh-pages` (SB Admin 6.0.2, Bootstrap 4.5.3, Pug/SCSS sources in `src/`, built pages in `dist/`: index, login, register, password, tables, charts, 401, 404, 500).
  - Dependencies: none
  - Expected result: written inventory of template pages/assets plus a gap list of missing requirements.
  - Status: Done (2026-09-15)

- **TASK-002 — Finalize microservice decomposition**
  - Description: define the definitive service list with a one-paragraph responsibility statement each. Baseline: `api-gateway`, `customer-auth-service`, `internal-identity-service`, `customer-service`, `catalog-service`, `inventory-service`, `cart-service`, `order-service`, `payment-service`, `notification-service`.
  - Dependencies: TASK-001
  - Expected result: `docs/architecture.md` section "Services" with a responsibility table.
  - Status: Done (2026-09-19)

- **TASK-003 — Decide on optional services**
  - Description: explicitly accept, defer, or reject `review-service`, `shipping-service`, `promotion-service`, `search-service`, `configuration-service`, recording the reason for each. Product reviews/ratings are a stated functional requirement, so decide whether they get their own service or live inside catalog.
  - Dependencies: TASK-002
  - Expected result: one decision record per optional service with accepted / deferred status.
  - Status: Done (2026-09-22)

- **TASK-004 — Define the service communication matrix**
  - Description: for each service pair specify REST vs gRPC vs Kafka and justify it. Document the rule: REST for client-facing APIs, gRPC for internal synchronous request/response on hot paths (cart to catalog price lookup, order to inventory stock check), Kafka for state-change notification and anything tolerant of eventual consistency.
  - Dependencies: TASK-002
  - Expected result: `docs/service-communication.md` with a matrix table and a justification per edge.
  - Status: Done (2026-09-21)

- **TASK-005 — Define database ownership map**
  - Description: assign every table/collection to exactly one owning service and choose PostgreSQL or MongoDB per store with reasoning. Enforce the rule that no service reads another service's database.
  - Dependencies: TASK-002
  - Expected result: `docs/database-design.md` section "Ownership" with a service / database / engine table.
  - Status: Done (2026-09-20)

- **TASK-006 — Design the full data model**
  - Description: for every table required (customers, customer_addresses, internal_users, roles, permissions, internal_user_roles, role_permissions, categories, products, product_categories, units, product_images, product_variants, inventories, inventory_transactions, warehouses, carts, cart_items, wishlists, wishlist_items, orders, order_items, order_status_history, payments, payment_transactions, payment_methods, countries, provinces, districts, wards, notifications, audit_logs, outbox_events) specify purpose, important columns, primary key, foreign keys, indexes, unique constraints, relationships, owning service, and engine choice. Do not create tables no requirement needs.
  - Dependencies: TASK-005
  - Expected result: `docs/database-design.md` complete, with an ERD per service.
  - Status: Done (2026-09-21)

- **TASK-007 — Design authentication and authorization architecture**
  - Description: specify the two fully separate account domains (customer vs internal), JWT claim structure, distinct issuer/audience per domain so a customer token can never open a dashboard API, access and refresh token lifetimes, refresh rotation, password hashing with BCrypt, where tokens are validated (gateway vs service), and how service-to-service calls authenticate.
  - Dependencies: TASK-002
  - Expected result: `docs/authentication.md` with sequence diagrams for register, login, refresh, logout, and a permission-protected dashboard call.
  - Status: Done (2026-09-21)

- **TASK-008 — Define the Kafka event catalog**
  - Description: list topics, producers, consumers, consumer groups, payload schemas, partition keys and ordering guarantees, retry policy, dead-letter topics, and the idempotency mechanism. Baseline events: CustomerRegistered, ProductCreated, ProductUpdated, InventoryUpdated, InventoryReserved, InventoryReservationFailed, OrderCreated, OrderConfirmed, OrderCancelled, PaymentSucceeded, PaymentFailed, OrderShipped, OrderDelivered.
  - Dependencies: TASK-004
  - Expected result: `docs/kafka-events.md` with a topic table and a JSON payload example per event.
  - Status: Done (2026-09-21)

- **TASK-009 — Define the caching strategy**
  - Description: decide what Redis caches (product detail, category tree, address hierarchy, refresh/session tokens), the key naming convention, TTL per key class, invalidation triggers (normally Kafka events), and explicitly what must never be cached (prices used at checkout, stock counts used for reservation, payment state, authorization decisions).
  - Dependencies: TASK-005
  - Expected result: `docs/caching.md` with a key / TTL / invalidation table.
  - Status: Done (2026-09-21)

- **TASK-010 — Define the distributed transaction strategy**
  - Description: identify every operation spanning services (checkout = order + inventory + payment; cancellation = order + inventory + refund). Choose saga orchestration vs choreography per flow with justification, define where the Outbox pattern is used, and specify the compensating action for each failure point.
  - Dependencies: TASK-008
  - Expected result: `docs/distributed-transactions.md` with a step / compensation table per flow.
  - Status: Done (2026-09-21)

- **TASK-011 — Publish the Phase 0 documentation set**
  - Description: consolidate TASK-002 to TASK-010 into `docs/` and review for contradictions before coding starts.
  - Dependencies: TASK-002, TASK-003, TASK-004, TASK-005, TASK-006, TASK-007, TASK-008, TASK-009, TASK-010
  - Expected result: complete, self-consistent `docs/` folder; the plan is clear enough for implementation to begin.
  - Status: Done (2026-09-22)

---

## Phase 1 — Development Environment

**Objective:** a workstation able to build, run, and debug every part of the stack.
**Expected outcome:** every tool installed and proven by a version command.

- **TASK-012 — Install and verify JDK 17**
  - Description: install a JDK 17 distribution (Temurin recommended), set `JAVA_HOME`, add it to `PATH`.
  - Dependencies: none
  - Expected result: `java -version` and `javac -version` both report 17.
  - Status: Done (2026-09-29) — verified retrospectively; installed before Phase 2

- **TASK-013 — Install and configure IntelliJ IDEA**
  - Description: install IntelliJ IDEA, register JDK 17 as the project SDK, add the Spring Boot, Docker, and Database plugins, enable annotation processing if Lombok is adopted.
  - Dependencies: TASK-012
  - Expected result: the IDE opens a Spring Boot project and runs a main class.
  - Status: Done (2026-09-29) — verified retrospectively; installed before Phase 2

- **TASK-014 — Install and verify Docker Desktop**
  - Description: install Docker Desktop with the WSL2 backend on Windows 11 and allocate enough memory (8 GB or more, since Kafka + PostgreSQL + MongoDB + Redis run together).
  - Dependencies: none
  - Expected result: `docker run hello-world` succeeds and `docker compose version` works.
  - Status: Done (2026-09-29) — verified retrospectively; installed before Phase 2

- **TASK-015 — Install Node.js LTS and Angular CLI**
  - Description: install Node.js LTS and the Angular CLI globally.
  - Dependencies: none
  - Expected result: `node -v`, `npm -v`, and `ng version` all succeed.
  - Status: Done (2026-09-29)

- **TASK-016 — Install client and inspection tools**
  - Description: install Postman or an IDE HTTP client, DBeaver or pgAdmin for PostgreSQL, MongoDB Compass, and RedisInsight.
  - Dependencies: TASK-014
  - Expected result: each tool connects to its datastore once Phase 3 is running.
  - Status: Done (2026-09-29)

- **TASK-017 — Install and configure Git**
  - Description: install Git, set `user.name` and `user.email`, configure `core.autocrlf` for Windows.
  - Dependencies: none
  - Expected result: `git --version` works and the identity is set.
  - Status: Done (2026-09-29) — verified retrospectively; installed before Phase 2

- **TASK-018 — Verify the complete toolchain**
  - Description: run one checklist confirming Java, the Maven wrapper, Docker, Node, Angular CLI, and Git all work from a fresh terminal.
  - Dependencies: TASK-012, TASK-013, TASK-014, TASK-015, TASK-016, TASK-017
  - Expected result: a signed-off environment checklist in `docs/local-development.md`.
  - Status: Done (2026-09-29)

---

## Phase 2 — Project Structure and Repository

**Objective:** one consistent repository layout and build setup that every later phase drops into.
**Expected outcome:** an empty but buildable skeleton with conventions locked in.

- **TASK-019 — Decide mono-repo vs multi-repo**
  - Description: compare one repository holding all services against one repository per service. For a solo/learning project a mono-repo is recommended (atomic cross-service changes, a single docker-compose, simpler onboarding); record the trade-off either way.
  - Dependencies: TASK-002
  - Expected result: decision recorded in `docs/architecture.md`.
  - Status: Done (2026-09-22)

- **TASK-020 — Initialize the Git repository**
  - Description: run `git init` at `F:\Projects\ministore`, add a `.gitignore` covering `target/`, `node_modules/`, `dist/`, `.idea/`, `.env`, and local secrets; define the branch strategy (`main` plus `feature/*`) and the commit message convention.
  - Dependencies: TASK-017, TASK-019
  - Expected result: repository initialized; the first commit contains only planning files and `.gitignore`.
  - Status: Done (2026-09-15) — completed ahead of order; see Change Log

- **TASK-021 — Create the root folder structure**
  - Description: create `services/` (one folder per microservice), `frontend/client`, `frontend/dashboard`, `infra/` (docker-compose and init scripts), `deploy/k8s`, `deploy/nginx`, and `docs/`. Leave `template/` untouched as the reference source.
  - Dependencies: TASK-020
  - Expected result: folder skeleton committed; `template/` unmodified.
  - Status: Done (2026-09-22)

- **TASK-022 — Set up the Maven build**
  - Description: create a parent aggregator POM pinning Java 17, the Spring Boot BOM, and the Spring Cloud BOM so every service inherits consistent versions; add the Maven wrapper.
  - Dependencies: TASK-021
  - Expected result: `mvnw -v` works and `mvnw clean install` succeeds on the empty aggregator.
  - Status: Done (2026-09-22)

- **TASK-023 — Create the shared common library**
  - Description: create a `common` module holding the standard error-response DTO, base exception types, the `@RestControllerAdvice` handler, a correlation-ID filter, and JWT parsing helpers. Deliberately keep business entities out of it so services are not coupled through a shared domain model.
  - Dependencies: TASK-022
  - Expected result: `common` builds and is importable; a documented rule on what may and may not live in it.
  - Status: Done (2026-09-22)

- **TASK-024 — Establish code style and naming conventions**
  - Description: add `.editorconfig` and a formatter config; fix naming conventions for packages (`com.ministore.<service>`), REST paths, database tables, and Kafka topics.
  - Dependencies: TASK-022
  - Expected result: `docs/coding-conventions.md`; the IDE formats consistently.
  - Status: Done (2026-09-22)

- **TASK-025 — Create README and documentation skeleton**
  - Description: write the root `README.md` (what the project is, how to run it) plus titled-but-empty docs files: architecture, database-design, api-design, kafka-events, service-communication, authentication, caching, distributed-transactions, local-development, docker, kubernetes, testing, deployment.
  - Dependencies: TASK-021
  - Expected result: documentation skeleton committed and linked from the README.
  - Status: Done (2026-09-22)

---

## Phase 3 — Infrastructure (local)

**Objective:** every backing service runs locally via Docker Compose, and the gateway skeleton exists.
**Expected outcome:** `docker compose up` brings up PostgreSQL, MongoDB, Redis, and Kafka, and the
api-gateway starts and answers a health check.
**Why here:** no business service can be built or tested before its datastore and broker exist.

- **TASK-026 — Compose service: PostgreSQL**
  - Description: add PostgreSQL to `infra/docker-compose.yml` with a named volume and an init script that creates one separate database per owning service (a shared instance for local development, separate logical databases to preserve data ownership).
  - Dependencies: TASK-021, TASK-014
  - Expected result: container healthy; each service database exists and is reachable from DBeaver.
  - Status: Done (2026-09-22)

- **TASK-027 — Compose service: MongoDB**
  - Description: add MongoDB with a named volume and root credentials supplied through environment variables.
  - Dependencies: TASK-026
  - Expected result: container healthy; MongoDB Compass connects.
  - Status: Done (2026-09-23)

- **TASK-028 — Compose service: Redis**
  - Description: add Redis with persistence configured and a password from the environment.
  - Dependencies: TASK-026
  - Expected result: container healthy; `redis-cli PING` returns PONG; RedisInsight connects.
  - Status: Done (2026-09-23)

- **TASK-029 — Compose service: Kafka**
  - Description: add Kafka in KRaft mode (no ZooKeeper) with correct internal/external listeners so both containers and host-run services can connect.
  - Dependencies: TASK-026
  - Expected result: broker healthy; a test topic can be created, produced to, and consumed from.
  - Status: Done (2026-09-23)

- **TASK-030 — Compose service: Kafka UI and database admin tools**
  - Description: add Kafka UI (and optionally pgAdmin / mongo-express) as development-only containers for inspecting topics, consumer groups, and lag.
  - Dependencies: TASK-029
  - Expected result: Kafka UI shows the broker, topics, and consumer groups in a browser.
  - Status: Done (2026-09-23)

- **TASK-031 — Externalize configuration and secrets**
  - Description: create `.env` (git-ignored) plus a committed `.env.example`; establish that every credential, URL, and key reaches the application through environment variables or Spring config, never hard-coded.
  - Dependencies: TASK-026
  - Expected result: no secret appears in any committed file; `.env.example` documents every required variable.
  - Status: Done (2026-09-23)

- **TASK-032 — Create the api-gateway skeleton**
  - Description: generate the Spring Cloud Gateway application with routes, timeouts, and CORS configured for the two Angular origins.
  - Dependencies: TASK-022, TASK-031
  - Expected result: gateway starts; an unmatched route returns a clean 404 from the standard error handler.
  - Status: Done (2026-09-23)

- **TASK-033 — Decide service discovery and configuration approach**
  - Description: evaluate whether Eureka and Spring Cloud Config are actually needed. Recommendation to justify: skip both initially, using static Compose hostnames locally and Kubernetes DNS + ConfigMaps/Secrets in production; adopt Eureka only if dynamic scaling and client-side load balancing become a real requirement.
  - Dependencies: TASK-032
  - Expected result: decision recorded in `docs/architecture.md`, with the trigger that would reverse it.
  - Status: Done (2026-09-23)

- **TASK-034 — Set up observability baseline**
  - Description: standardize structured logging, a correlation ID propagated across REST, gRPC, and Kafka calls, and Spring Boot Actuator health and info endpoints on every service template.
  - Dependencies: TASK-023, TASK-032
  - Expected result: a request can be traced across services by correlation ID in the logs.
  - Status: Done (2026-09-23)

- **TASK-035 — Verify the infrastructure end to end**
  - Description: write and run a smoke checklist proving connectivity to PostgreSQL, MongoDB, Redis, and Kafka from both a host-run service and a containerized one.
  - Dependencies: TASK-026, TASK-027, TASK-028, TASK-029, TASK-032
  - Expected result: `docs/local-development.md` contains a verified startup and smoke-test procedure.
  - Status: Done (2026-09-23)

---

## Phase 4 — Authentication and Authorization

**Objective:** two completely separate account domains, JWT issuance and validation, and RBAC for
internal users.
**Expected outcome:** a customer can register and log in; an internal user logs into the dashboard
with roles and permissions; a customer token is rejected by every dashboard API.
**Why here:** every later service depends on an authenticated principal, so identity must exist first.

- **TASK-036 — Create the customer-auth-service skeleton**
  - Description: generate the Spring Boot service owning customer credentials and tokens only (not profile data), with its own PostgreSQL database.
  - Dependencies: TASK-034
  - Expected result: service starts, connects to its database, and reports healthy.
  - Status: Done (2026-09-23)

- **TASK-037 — Customer authentication schema and migrations**
  - Description: add Flyway and create the credential tables (customer account id, email unique, password hash, status, email-verified flag, timestamps) plus refresh-token storage; add the unique index on email.
  - Dependencies: TASK-036, TASK-006
  - Expected result: migrations run on startup; the schema matches the design document.
  - Status: Done (2026-09-23)

- **TASK-038 — Customer registration API**
  - Description: implement `POST /auth/customers/register` with bean validation on the request DTO, duplicate-email handling, BCrypt password hashing, and a `CustomerRegistered` event for customer-service to build the profile.
  - Dependencies: TASK-037
  - Expected result: valid input creates an account; a duplicate email returns 409 with the standard error body.
  - Status: Done (2026-09-24)

- **TASK-039 — Customer login and JWT issuance**
  - Description: implement `POST /auth/customers/login` returning an access token and a refresh token, with claims carrying subject, issuer, audience `customer`, and expiry.
  - Dependencies: TASK-038, TASK-007
  - Expected result: correct credentials return both tokens; wrong credentials return 401 without revealing which field was wrong.
  - Status: Done (2026-09-24)

- **TASK-040 — Refresh token rotation and logout**
  - Description: implement refresh and logout, storing refresh tokens in Redis with TTL, rotating on each use, and revoking on logout so a stolen token cannot be replayed.
  - Dependencies: TASK-039, TASK-028
  - Expected result: refresh returns a new token pair and invalidates the old one; logout makes the refresh token unusable.
  - Status: Done (2026-09-24)
- **TASK-041 — Create the internal-identity-service skeleton**
  - Description: generate the separate service for employee accounts, roles, and permissions, with its own PostgreSQL database — physically separate from customer credentials.
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Done (2026-09-24)

- **TASK-042 — Internal RBAC schema and migrations**
  - Description: create `internal_users`, `roles`, `permissions`, `internal_user_roles`, and `role_permissions`, with unique constraints on role name and permission code and indexes on the join tables; seed a bootstrap administrator and a base permission set.
  - Dependencies: TASK-041, TASK-006
  - Expected result: migrations run; the seeded administrator can be queried.
  - Status: Done (2026-09-24)

- **TASK-043 — Internal login and token issuance**
  - Description: implement internal login issuing a JWT with audience `internal` and the user's permission codes (or a reference used to resolve them), keeping the issuer and signing configuration separate from the customer domain.
  - Dependencies: TASK-042, TASK-007
  - Expected result: an internal user logs in; the token's audience and claims differ from a customer token.
  - Status: Done (2026-09-25)

- **TASK-044 — Role management APIs**
  - Description: implement create, read, update, delete, and list for roles, guarded by the corresponding permissions, using DTOs rather than entities.
  - Dependencies: TASK-043
  - Expected result: roles can be managed through the API; validation errors return 400 with field details.
  - Status: Done (2026-09-25)

- **TASK-045 — Permission management and role assignment APIs**
  - Description: implement permission listing/creation, assigning permissions to roles, and assigning roles to internal accounts.
  - Dependencies: TASK-044
  - Expected result: an account's effective permissions change correctly after a role or permission change.
  - Status: Done (2026-09-25)

- **TASK-046 — Permission-based authorization enforcement**
  - Description: implement method- or route-level permission checks (for example `@PreAuthorize` against permission codes) so every dashboard API declares the permission it requires.
  - Dependencies: TASK-045
  - Expected result: an account lacking the permission receives 403; the same call succeeds once the permission is granted.
  - Status: Done (2026-09-25)

- **TASK-047 — Gateway token validation and route protection**
  - Description: configure the api-gateway to validate JWTs, route `/api/customer/**` and `/api/internal/**` to the correct services, and reject a token whose audience does not match the route family.
  - Dependencies: TASK-039, TASK-043, TASK-032
  - Expected result: a customer token on an internal route returns 401/403 at the gateway and never reaches the service.
  - Status: Done (2026-09-28)

- **TASK-048 — Service-to-service authentication**
  - Description: decide and implement how internal calls authenticate (propagated user token vs a service token vs network-level trust), and document the trade-offs.
  - Dependencies: TASK-047
  - Expected result: an internal endpoint rejects an unauthenticated direct call that bypasses the gateway.
  - Status: Done (2026-09-28)

- **TASK-049 — Audit logging for administrative operations**
  - Description: record actor, action, target, timestamp, IP, and outcome for sensitive internal operations (login, role/permission changes, product and price changes, order status overrides); decide the owning service and store.
  - Dependencies: TASK-046, TASK-006
  - Expected result: every sensitive action produces exactly one audit record that is queryable.
  - Status: Done (2026-09-28)

- **TASK-050 — Phase 4 test suite**
  - Description: unit tests for token and password logic; integration tests for register, login, refresh, and logout; security tests for expired, tampered, wrong-audience, and missing tokens, and for permission denial.
  - Dependencies: TASK-036 to TASK-049
  - Expected result: all Phase 4 tests pass and run in CI.
  - Status: Done (2026-09-29)

---

## Phase 5 — Address Management

**Objective:** the country / province / district / ward hierarchy and customer addresses that
reference it.
**Why here:** customer addresses, checkout, and shipping all depend on this reference data.

- **TASK-051 — Decide the owner of administrative reference data**
  - Description: choose between a dedicated `address-service` and putting the hierarchy inside `customer-service`. Recommendation to justify: keep it inside customer-service initially (small, read-mostly reference data with one consumer) and split it out only if order or shipping need it independently.
  - Dependencies: TASK-005
  - Expected result: ownership decision recorded in `docs/architecture.md`.
  - Status: Done (2026-09-29)

- **TASK-052 — Administrative hierarchy schema and migrations**
  - Description: create `countries`, `provinces`, `districts`, and `wards` with parent foreign keys country to province to district to ward, a unique code per level, and an index on each parent id for fast child lookups.
  - Dependencies: TASK-051, TASK-006
  - Expected result: migrations run; the four-level hierarchy can be traversed by query.
  - Status: Done (2026-09-29)

- **TASK-053 — Seed administrative data**
  - Description: import a real dataset (Vietnam provinces, districts, wards) through a repeatable migration or a seed job rather than inserting rows by hand.
  - Dependencies: TASK-052
  - Expected result: the hierarchy is populated and row counts per level are verified.
  - Status: Not started — a DEVELOPMENT FIXTURE now exists at `infra/postgres/dev-seed/01-address-hierarchy-dev.sql` with four INVENTED ward codes so TASK-091 can be built; see Change Log v9.6. The real dataset import this task specifies is untouched, and the fixture rows are identifiable by their out-of-range 9xxxxx codes

- **TASK-054 — Hierarchy lookup APIs**
  - Description: implement cascading read endpoints: list countries, provinces by country, districts by province, wards by district, with pagination where the result set is large.
  - Dependencies: TASK-053
  - Expected result: endpoints return correct children and can drive a cascading dropdown.
  - Status: Done (2026-09-29) — endpoints verified against an empty hierarchy; the populated-dropdown half needs TASK-053

- **TASK-055 — Cache the hierarchy in Redis**
  - Description: cache lookup responses with a long TTL since the data almost never changes; document the key scheme and the manual invalidation path.
  - Dependencies: TASK-054, TASK-009
  - Expected result: repeat lookups are served from cache; the latency improvement is recorded.
  - Status: Done (2026-09-29) — caching verified; the latency figure is deferred to TASK-057

- **TASK-056 — Customer address book APIs**
  - Description: implement `customer_addresses` with foreign keys into the hierarchy plus free-text street detail, a default-address flag where exactly one address may be default, and create/update/delete/list endpoints that validate the ward truly belongs to the stated district, province, and country.
  - Dependencies: TASK-054, TASK-007
  - Expected result: an inconsistent hierarchy is rejected with 400; setting a new default clears the previous one.
  - Status: Done (2026-10-17)

- **TASK-057 — Phase 5 test suite**
  - Description: integration tests for hierarchy traversal, hierarchy-consistency validation, the default-address invariant, and cache hit behaviour.
  - Dependencies: TASK-052, TASK-053, TASK-054, TASK-055, TASK-056
  - Expected result: all Phase 5 tests pass.
  - Status: Not started

---

## Phase 6 — Catalog

**Objective:** categories, products, variants, images, and the public browsing and search APIs.
**Why here:** catalog is the source of truth that inventory, cart, and order all read from.

- **TASK-058 — Create the catalog-service skeleton**
  - Description: generate the service with its own database plus the standard exception handler, logging, and actuator setup.
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Done (2026-09-29)

- **TASK-059 — Choose the catalog datastore**
  - Description: decide PostgreSQL vs MongoDB for catalog and justify it. Points to weigh: products have a stable relational structure and need joins to categories and units, while variant attributes are naturally schemaless. A hybrid (relational core with JSONB attributes) is a legitimate third option.
  - Dependencies: TASK-005
  - Expected result: decision with reasoning in `docs/database-design.md`.
  - Status: Done (2026-09-29)

- **TASK-060 — Category schema and migrations**
  - Description: create `categories` supporting a tree through a self-referencing parent id, with unique slug, display order, active flag, and an index on parent id.
  - Dependencies: TASK-059
  - Expected result: a multi-level category tree can be stored and queried.
  - Status: Done (2026-09-29)

- **TASK-061 — Product, image, variant, and unit schema**
  - Description: create `units`, `products` (unique sku, name, slug, description, base price, unit id, status, timestamps), `product_images` (product id, url, sort order, primary flag), and `product_variants` where needed, with indexes on sku, slug, and status.
  - Dependencies: TASK-060
  - Expected result: migrations run; a product with images and variants persists correctly.
  - Status: Done (2026-09-30)

- **TASK-062 — Product-to-category association**
  - Description: create `product_categories` as a many-to-many join with a composite primary key and indexes in both directions.
  - Dependencies: TASK-061
  - Expected result: a product can belong to several categories and be listed from either side.
  - Status: Done (2026-09-30)

- **TASK-063 — Category management APIs (internal)**
  - Description: implement create, update, delete, and tree listing, each guarded by a catalog permission, with validation preventing cycles in the tree.
  - Dependencies: TASK-062, TASK-046
  - Expected result: categories are manageable from the dashboard; a cycle attempt returns 400.
  - Status: Done (2026-09-30)

- **TASK-064 — Product management APIs and image handling (internal)**
  - Description: implement product create, update, publish/unpublish, and delete, plus the image upload strategy (decide local volume vs object storage) with URLs stored in `product_images`.
  - Dependencies: TASK-063
  - Expected result: a product with images can be created and edited from the dashboard.
  - Status: Done (2026-10-01)

- **TASK-065 — Public browsing APIs**
  - Description: implement product listing with pagination, sorting, category filter, and price filter, plus a product detail endpoint returning images, variants, and category information.
  - Dependencies: TASK-064
  - Expected result: the client shop and product-detail pages can be driven entirely by these endpoints.
  - Status: Done (2026-10-01)

- **TASK-066 — Product search**
  - Description: choose and implement search. Recommendation to justify: start with PostgreSQL full-text search (no extra infrastructure, adequate at this catalogue size) and introduce a dedicated search-service with Elasticsearch only if relevance, typo tolerance, or faceting demand it.
  - Dependencies: TASK-065
  - Expected result: keyword search returns relevant products at acceptable latency; the decision and its reversal trigger are documented.
  - Status: Done (2026-10-01)

- **TASK-067 — Redis caching for catalog reads**
  - Description: cache product detail and the category tree per the caching document, with invalidation driven by product and category change events.
  - Dependencies: TASK-065, TASK-009
  - Expected result: an edited product is served fresh immediately; unchanged products are served from cache.
  - Status: Done (2026-10-01)

- **TASK-068 — Publish catalog events**
  - Description: publish ProductCreated, ProductUpdated, ProductDeleted, and price-change events through an outbox table so the event and the database change commit atomically.
  - Dependencies: TASK-064, TASK-008
  - Expected result: events appear on the topic in Kafka UI; no event is lost if the service crashes after commit.
  - Status: Done (2026-10-09)

- **TASK-069 — gRPC product lookup endpoint**
  - Description: define the proto and implement the server used by cart and order for product and price lookups, documenting why gRPC beats REST here (typed contract, lower overhead, hot internal path).
  - Dependencies: TASK-065, TASK-004
  - Expected result: a gRPC client retrieves product and price data; the contract is committed.
  - Status: Done (2026-10-09)

- **TASK-070 — Phase 6 test suite**
  - Description: unit tests for catalog business rules, integration tests over a Testcontainers database, controller tests for browsing endpoints, and a test asserting the outbox publishes the expected events.
  - Dependencies: TASK-058, TASK-060, TASK-061, TASK-063, TASK-064, TASK-065, TASK-068, TASK-069
  - Expected result: all Phase 6 tests pass.
  - Status: Done (2026-10-09)

---

## Phase 7 — Inventory

**Objective:** stock levels, stock movement history, and reservation semantics for checkout.
**Why here:** inventory records are created from catalog events, and order checkout reserves stock.

- **TASK-071 — Create the inventory-service skeleton**
  - Description: generate the service with its own PostgreSQL database (stock needs transactional guarantees, which is the reason for choosing a relational store here).
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Done (2026-10-09)

- **TASK-072 — Inventory schema and migrations**
  - Description: create `warehouses` (if multi-warehouse is in scope), `inventories` (product/variant reference, warehouse, quantity on hand, reserved quantity, version column for optimistic locking, unique constraint per product and warehouse), and `inventory_transactions` (append-only movement log with type, quantity delta, reference order, actor, timestamp).
  - Dependencies: TASK-071, TASK-006
  - Expected result: migrations run; available quantity is derivable as on-hand minus reserved.
  - Status: Done (2026-10-09)

- **TASK-073 — Stock query APIs and gRPC stock check**
  - Description: implement a REST endpoint for dashboard stock views and a gRPC method for fast availability checks used by cart and order.
  - Dependencies: TASK-072, TASK-069
  - Expected result: both interfaces return consistent availability for the same product.
  - Status: Done (2026-10-09)

- **TASK-074 — Stock reservation and release APIs**
  - Description: implement reserve, confirm, and release operations that are idempotent by reservation key, wrapped in a transaction, and protected against oversell by optimistic locking, writing one `inventory_transactions` row per movement.
  - Dependencies: TASK-073
  - Expected result: replaying the same reservation request does not double-reserve; concurrent reservations never drive available stock below zero.
  - Status: Done (2026-10-11)

- **TASK-075 — Consume product events**
  - Description: consume ProductCreated to create the initial inventory row and ProductDeleted to deactivate it, idempotently.
  - Dependencies: TASK-074, TASK-068
  - Expected result: creating a product in catalog produces an inventory row automatically.
  - Status: Done (2026-10-11)

- **TASK-076 — Consume OrderCreated and reserve stock**
  - Description: consume OrderCreated, attempt reservation for every line, and publish InventoryReserved or InventoryReservationFailed with the reason.
  - Dependencies: TASK-074, TASK-008
  - Expected result: an order for available stock yields InventoryReserved; an order exceeding stock yields a failure event naming the offending line.
  - Status: Done (2026-10-11)

- **TASK-077 — Consume cancellation and payment failure events**
  - Description: consume OrderCancelled and PaymentFailed to release reservations, and consume order completion to convert a reservation into an outbound movement.
  - Dependencies: TASK-076
  - Expected result: cancelling an order returns the reserved quantity to available stock exactly once.
  - Status: Done (2026-10-11)

- **TASK-078 — Phase 7 test suite**
  - Description: unit tests for reservation arithmetic, a concurrency test proving no oversell under parallel reservations, an idempotency test for repeated events, and Kafka integration tests with Testcontainers.
  - Dependencies: TASK-071, TASK-072, TASK-073, TASK-074, TASK-075, TASK-076, TASK-077
  - Expected result: all Phase 7 tests pass, including the concurrency case.
  - Status: Done (2026-10-11)

---

## Phase 8 — Customer and Cart

**Objective:** the customer profile domain plus cart and wishlist.
**Why here:** requires identity (Phase 4), addresses (Phase 5), and catalog (Phase 6).

- **TASK-079 — Create the customer-service skeleton**
  - Description: generate the service owning profile data, addresses, and the address hierarchy if TASK-051 placed it here, with its own database.
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Done (2026-10-12)

- **TASK-080 — Customer profile schema and APIs**
  - Description: create the `customers` table (auth account reference, full name, phone, gender, date of birth, avatar, status, timestamps) and implement get-my-profile and update-my-profile endpoints scoped strictly to the authenticated customer.
  - Dependencies: TASK-079, TASK-039
  - Expected result: a customer can read and edit only their own profile; accessing another id returns 403.
  - Status: Done (2026-10-13)

- **TASK-081 — Link registration to profile creation**
  - Description: consume CustomerRegistered from customer-auth-service to create the profile row idempotently, giving one clear example of eventual consistency and why it is acceptable here.
  - Dependencies: TASK-080, TASK-038
  - Expected result: registering creates the profile automatically; replaying the event creates no duplicate.
  - Status: Done (2026-10-14)

- **TASK-082 — Create the cart-service skeleton**
  - Description: generate the service that owns carts and wishlists.
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Done (2026-10-17)

- **TASK-083 — Choose the cart datastore**
  - Description: decide among Redis (fast, natural TTL, volatile), MongoDB (flexible document, durable), and PostgreSQL (transactional, relational). Recommendation to justify: Redis for guest carts with TTL plus a durable store for logged-in carts, or a single durable store for simplicity.
  - Dependencies: TASK-005
  - Expected result: decision with reasoning in `docs/database-design.md`.
  - Status: Done (2026-10-17) — satisfied by Q-006 (v1.1); see Change Log v7.3

- **TASK-084 — Cart model and APIs**
  - Description: implement `carts` and `cart_items` and the endpoints for get cart, add item, update quantity, remove item, and clear cart, storing product id, quantity, and a price snapshot with the rule that the authoritative price is re-checked at checkout.
  - Dependencies: TASK-083
  - Expected result: cart operations behave correctly and totals recompute after each change.
  - Status: Done (2026-10-26) — see Change Log v8.0 for the CLARIFICATION and v8.1 for the implementation. Customer carts only; guest carts and merge are TASK-086, and enrichment with price, name and image is TASK-085

- **TASK-085 — Cart enrichment and stock validation**
  - Description: enrich cart responses with product name, image, and current price via gRPC to catalog, and flag lines whose stock is insufficient via gRPC to inventory.
  - Dependencies: TASK-084, TASK-069, TASK-073
  - Expected result: the cart page shows live product data and an out-of-stock warning per line.
  - Status: Done (2026-10-26) — see Change Log v8.3. Live wire verification of the two new contract fields and of `inventory:read` over a real connection is still outstanding

- **TASK-086 — Guest cart and merge on login**
  - Description: support an anonymous cart keyed by a client token and merge it into the customer cart at login, defining the quantity conflict rule (sum vs take maximum).
  - Dependencies: TASK-085, TASK-039
  - Expected result: items added before login survive login and merge per the documented rule.
  - Status: Done (2026-10-27) — see Change Log v8.4 for the CLARIFICATION and v8.5 for the implementation

- **TASK-087 — Wishlist schema and APIs**
  - Description: implement `wishlists` and `wishlist_items` with add, remove, list, and move-to-cart, with a unique constraint preventing duplicate products in one wishlist.
  - Dependencies: TASK-084
  - Expected result: the client wishlist page is fully functional; adding a duplicate is a no-op or 409 per the documented choice.
  - Status: Done (2026-10-27) — see Change Log v8.6. One implicit `My Wishlist` per customer, duplicate save is a no-op, and move-to-cart adds before it deletes

- **TASK-088 — Phase 8 test suite**
  - Description: unit tests for cart arithmetic and merge rules, integration tests for cart and wishlist endpoints, and contract tests for the gRPC calls to catalog and inventory.
  - Dependencies: TASK-079, TASK-080, TASK-081, TASK-082, TASK-084, TASK-085, TASK-086, TASK-087
  - Expected result: all Phase 8 tests pass.
  - Status: Done (2026-10-28) — see Change Log v8.7 for the scope CLARIFICATION and v8.8 for the work. 298 tests across eight modules; `api-gateway` and `address-service` remain untested and out of scope

---

## Phase 9 — Order

**Objective:** checkout, order creation, the order lifecycle, and the saga coordinating inventory
and payment.
**Why here:** orders consume cart, catalog, inventory, and addresses, so all of those must exist.

- **TASK-089 — Create the order-service skeleton**
  - Description: generate the service with its own PostgreSQL database (orders are money-adjacent and require strong transactional guarantees).
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Done (2026-10-28) — see Change Log v8.9 for the two-chain DECISION and v9.0 for the work. Healthy on 8098; that a token valid for one chain is rejected by the other remains unverified until TASK-094/096 give it observable endpoints

- **TASK-090 — Order schema and migrations**
  - Description: create `orders` (unique order number, customer id, status, shipping address snapshot, payment method, subtotal, shipping fee, discount, total, currency, timestamps), `order_items` (product id, name and price snapshot, quantity, line total), `order_status_history` (from status, to status, actor, reason, timestamp), and `outbox_events`; index customer id, status, and created date.
  - Dependencies: TASK-089, TASK-006
  - Expected result: migrations run; an order with items and history persists correctly.
  - Status: Done (2026-10-28) — see Change Log v9.1 for the CLARIFICATION, v9.2 for the work and v9.3 for the migration-immutability correction. Flyway V1 applies from an empty schema; five tables, twelve indexes, ten CHECK constraints, all verified against real PostgreSQL

- **TASK-091 — Checkout validation**
  - Description: implement checkout preparation: load the cart, re-fetch authoritative prices from catalog, verify availability with inventory, validate that the chosen address belongs to the customer, and compute all totals server-side so a tampered client cannot change the price.
  - Dependencies: TASK-090, TASK-085, TASK-056
  - Expected result: checkout rejects stale prices, unavailable stock, and foreign addresses with clear error codes.
  - Status: Not started

- **TASK-092 — Order creation and OrderCreated event**
  - Description: create the order in status PENDING, write the OrderCreated event to the outbox in the same transaction, and clear the cart only after the order commits.
  - Dependencies: TASK-091, TASK-008
  - Expected result: one committed order produces exactly one OrderCreated event.
  - Status: Not started

- **TASK-093 — Order state machine**
  - Description: define and enforce allowed transitions (PENDING, CONFIRMED, PAID, PROCESSING, SHIPPED, DELIVERED, CANCELLED, REFUNDED), reject illegal transitions, and write one `order_status_history` row per change.
  - Dependencies: TASK-092
  - Expected result: an illegal transition returns 409 and writes no history row.
  - Status: Not started

- **TASK-094 — Customer order history APIs**
  - Description: implement list-my-orders with pagination and status filtering, plus order detail scoped to the owning customer.
  - Dependencies: TASK-093
  - Expected result: a customer sees only their own orders; another customer's order id returns 403 or 404 per the documented choice.
  - Status: Not started

- **TASK-095 — Order tracking API**
  - Description: expose the status timeline built from `order_status_history` for the tracking page.
  - Dependencies: TASK-094
  - Expected result: the tracking endpoint returns an ordered timeline with timestamps.
  - Status: Not started

- **TASK-096 — Internal order management APIs**
  - Description: implement dashboard endpoints to search orders across customers, view details, and change status, each guarded by a permission and writing an audit record.
  - Dependencies: TASK-093, TASK-046, TASK-049
  - Expected result: an internal user with the permission can advance an order; one without it receives 403.
  - Status: Not started

- **TASK-097 — Checkout saga implementation**
  - Description: implement the saga coordinating order, inventory, and payment. Recommendation to justify: orchestration inside order-service, because the order owns the outcome and orchestration keeps failure and compensation logic in one readable place, whereas choreography would scatter it across services.
  - Dependencies: TASK-092, TASK-076, TASK-010
  - Expected result: the happy path moves PENDING to CONFIRMED to PAID; every step is recorded and replayable.
  - Status: Not started

- **TASK-098 — Compensating actions and cancellation**
  - Description: implement cancellation by the customer (only while permitted) and by the system on failure, publishing OrderCancelled so inventory releases stock and payment refunds where money was captured.
  - Dependencies: TASK-097, TASK-077
  - Expected result: a failure at any saga step leaves no reserved stock and no orphaned captured payment.
  - Status: Not started

- **TASK-099 — Consume inventory and payment events**
  - Description: consume InventoryReserved, InventoryReservationFailed, PaymentSucceeded, and PaymentFailed idempotently and advance or fail the order accordingly.
  - Dependencies: TASK-097
  - Expected result: duplicate event delivery never double-advances an order.
  - Status: Not started

- **TASK-100 — Phase 9 test suite**
  - Description: unit tests for the state machine and total calculation, integration tests for checkout and order creation, and saga tests covering success, stock failure, and payment failure.
  - Dependencies: TASK-089, TASK-090, TASK-091, TASK-092, TASK-093, TASK-094, TASK-095, TASK-096, TASK-097, TASK-098, TASK-099
  - Expected result: all Phase 9 tests pass, including both compensation paths.
  - Status: Not started

---

## Phase 10 — Payment

**Objective:** Cash on Delivery and PayPal, recorded transactionally and reported through events.
**Why here:** a payment always belongs to an order, so orders must exist first.

- **TASK-101 — Create the payment-service skeleton**
  - Description: generate the service with its own PostgreSQL database.
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Not started

- **TASK-102 — Payment schema and migrations**
  - Description: create `payment_methods` (code, display name, enabled flag), `payments` (order id, method, amount, currency, status, provider reference, timestamps), and `payment_transactions` (append-only attempt log with provider payload, result code, message, timestamp); index order id, unique on provider reference.
  - Dependencies: TASK-101, TASK-006
  - Expected result: migrations run; a payment with its attempt history persists correctly.
  - Status: Not started

- **TASK-103 — Cash on Delivery flow**
  - Description: implement COD, where the payment is recorded PENDING at order time and marked PAID when delivery is confirmed, publishing the matching events.
  - Dependencies: TASK-102, TASK-099
  - Expected result: a COD order reaches CONFIRMED without an online payment and reaches PAID on delivery confirmation.
  - Status: Not started

- **TASK-104 — PayPal sandbox setup**
  - Description: create the PayPal developer sandbox application, obtain the client id and secret, and wire them in through environment variables only, never committed.
  - Dependencies: TASK-031
  - Expected result: credentials load from configuration and a sandbox token call succeeds.
  - Status: Blocked — see Q-007

- **TASK-105 — PayPal order creation and capture**
  - Description: implement create-payment (returning the PayPal approval link) and capture-payment, recording every provider call in `payment_transactions`.
  - Dependencies: TASK-104, TASK-102
  - Expected result: a sandbox payment can be created, approved in the browser, and captured, with the provider reference stored.
  - Status: Not started

- **TASK-106 — PayPal webhook handling**
  - Description: implement the webhook endpoint with signature verification, handling asynchronous completion and failure notifications, treating the webhook as the authoritative confirmation rather than the browser redirect.
  - Dependencies: TASK-105
  - Expected result: an unsigned or tampered webhook is rejected; a valid one updates payment status exactly once.
  - Status: Not started

- **TASK-107 — Publish payment events**
  - Description: publish PaymentSucceeded, PaymentFailed, and refund events through the outbox so order-service can advance or compensate.
  - Dependencies: TASK-106, TASK-008
  - Expected result: capturing a sandbox payment drives the order to PAID purely through the event path.
  - Status: Not started

- **TASK-108 — Payment idempotency and retries**
  - Description: enforce an idempotency key per payment attempt, guard against double capture, and define the retry and timeout policy for provider calls.
  - Dependencies: TASK-107
  - Expected result: a repeated capture request never charges twice and returns the original result.
  - Status: Not started

- **TASK-109 — Phase 10 test suite**
  - Description: unit tests for payment state transitions, integration tests against a stubbed provider, a webhook signature verification test, and a manual sandbox end-to-end checklist.
  - Dependencies: TASK-101, TASK-102, TASK-103, TASK-105, TASK-106, TASK-107, TASK-108
  - Expected result: all Phase 10 tests pass and the sandbox checklist is signed off.
  - Status: Not started

---

## Phase 11 — Notification

**Objective:** customer notifications driven by order and payment events.
**Why here:** it consumes events produced by Phases 9 and 10.

- **TASK-110 — Create the notification-service skeleton**
  - Description: generate the service as a Kafka consumer with a small read API.
  - Dependencies: TASK-034
  - Expected result: service starts and reports healthy.
  - Status: Not started

- **TASK-111 — Choose the notification datastore**
  - Description: decide the store and justify it. Recommendation: MongoDB, because notification payloads vary in shape per type, the data is append-mostly with no cross-entity joins, and volume grows quickly.
  - Dependencies: TASK-005
  - Expected result: decision with reasoning in `docs/database-design.md`.
  - Status: Not started

- **TASK-112 — Notification model**
  - Description: define the document with recipient customer id, type, title, body, payload, read flag, channel, and created timestamp, indexed by recipient and creation time.
  - Dependencies: TASK-111
  - Expected result: notifications persist and are queryable per customer, newest first.
  - Status: Not started

- **TASK-113 — Consume domain events into notifications**
  - Description: consume OrderCreated, OrderConfirmed, OrderCancelled, PaymentSucceeded, PaymentFailed, OrderShipped, and OrderDelivered idempotently and render each into a notification.
  - Dependencies: TASK-112, TASK-107
  - Expected result: placing an order produces exactly one notification, even if the event is redelivered.
  - Status: Not started

- **TASK-114 — Email channel**
  - Description: implement email delivery with templates, using MailHog or an equivalent locally, with failures retried and never blocking the consumer.
  - Dependencies: TASK-113
  - Expected result: an order confirmation email appears in the local mail catcher.
  - Status: Not started

- **TASK-115 — Customer notification APIs**
  - Description: implement list my notifications with pagination, unread count, mark one as read, and mark all as read.
  - Dependencies: TASK-113
  - Expected result: the client notification UI can be driven entirely by these endpoints.
  - Status: Not started

- **TASK-116 — Phase 11 test suite**
  - Description: consumer tests for each event type, an idempotency test for redelivery, and integration tests for the read APIs.
  - Dependencies: TASK-110, TASK-112, TASK-113, TASK-114, TASK-115
  - Expected result: all Phase 11 tests pass.
  - Status: Not started

---

## Phase 12 — Angular Client Application

**Objective:** the customer-facing Angular app built on the existing vegefoods template.
**Why here:** it consumes the APIs from Phases 4, 5, 6, 8, 9, and 10.
**Template note:** `template/client/vegefoods_template` is a static Bootstrap 4 + jQuery theme, not an
Angular project. It must be ported into Angular, not replaced, and the original folder stays untouched.

- **TASK-117 — Inspect and inventory the client template**
  - Description: catalogue the template pages (index, shop, product-single, cart, checkout, wishlist, about, blog, blog-single, contact), the CSS bundle (style.css plus animate, aos, owl-carousel, magnific-popup, ionicons, flaticon, icomoon), the JS bundle (jQuery 3.2.1, popper, bootstrap, owl.carousel, aos, waypoints, stellar, magnific-popup, main.js), and note which jQuery plugins must be kept, replaced with Angular equivalents, or dropped.
  - Dependencies: TASK-001
  - Expected result: a page-to-component mapping table and a decision per third-party script.
  - Status: Not started

- **TASK-118 — Create the Angular client application**
  - Description: run `ng new` into `frontend/client` with routing and SCSS, keeping the template folder as a read-only source of markup and styles.
  - Dependencies: TASK-015, TASK-021, TASK-117
  - Expected result: `ng serve` shows the default app; `template/` is unchanged.
  - Status: Not started

- **TASK-119 — Integrate template assets**
  - Description: copy fonts, images, CSS, and SCSS into `src/assets`, import the theme styles through `styles.scss`, and register the required scripts in `angular.json`, explaining why jQuery-based widgets are registered globally and what the risks are.
  - Dependencies: TASK-118
  - Expected result: a page rendered with template markup looks identical to the original static page.
  - Status: Not started

- **TASK-120 — Build the layout shell**
  - Description: convert the repeated header, navigation, footer, and loader markup into reusable Angular components with a router outlet in between.
  - Dependencies: TASK-119
  - Expected result: every route renders inside the shared shell with no duplicated markup.
  - Status: Not started

- **TASK-121 — Routing and lazy-loaded feature modules**
  - Description: define routes for home, shop, product detail, cart, checkout, wishlist, account, orders, and static pages, splitting features into lazy-loaded modules.
  - Dependencies: TASK-120
  - Expected result: navigation works without full page reloads and feature bundles load on demand.
  - Status: Not started

- **TASK-122 — Core HTTP layer and interceptors**
  - Description: implement the environment-based API base URL, an auth interceptor attaching the access token, a refresh interceptor retrying once on 401 and redirecting to login on failure, and a global error interceptor mapping the standard backend error body to user-facing messages.
  - Dependencies: TASK-121, TASK-040
  - Expected result: an expired access token is refreshed transparently; a hard auth failure lands on the login page.
  - Status: Not started

- **TASK-123 — Authentication pages and guards**
  - Description: build register, login, and logout with reactive forms and validation, store tokens per the documented strategy, and add a guard protecting account, checkout, orders, and wishlist routes.
  - Dependencies: TASK-122, TASK-038, TASK-039
  - Expected result: an anonymous visitor is redirected away from protected routes and returned after login.
  - Status: Not started

- **TASK-124 — Shop, category, and search pages**
  - Description: wire the shop page to the catalog listing API with pagination, category filter, price filter, and sorting, and implement the search box against the search endpoint.
  - Dependencies: TASK-123, TASK-065, TASK-066
  - Expected result: browsing, filtering, and searching return live data with loading and empty states handled.
  - Status: Not started

- **TASK-125 — Product detail page**
  - Description: wire product-single to the detail API, including the image gallery, variant selection, quantity control, add-to-cart, and add-to-wishlist actions.
  - Dependencies: TASK-124
  - Expected result: the page renders live product data and both actions work.
  - Status: Not started

- **TASK-126 — Cart page**
  - Description: wire the cart page to the cart API with quantity update, line removal, totals, and out-of-stock warnings, with a shared cart state service driving the header badge.
  - Dependencies: TASK-125, TASK-084, TASK-085
  - Expected result: cart changes update instantly and survive a page reload.
  - Status: Not started

- **TASK-127 — Wishlist page**
  - Description: wire the wishlist page to the wishlist API including move-to-cart and removal.
  - Dependencies: TASK-126, TASK-087
  - Expected result: wishlist operations work end to end.
  - Status: Not started

- **TASK-128 — Checkout page**
  - Description: build checkout with a saved-address selector plus a new-address form using cascading country, province, district, and ward dropdowns, a payment method choice of COD or PayPal, an order summary, and server-side total confirmation before submission.
  - Dependencies: TASK-127, TASK-054, TASK-091
  - Expected result: a checkout completes and creates a real order; validation errors surface per field.
  - Status: Not started

- **TASK-129 — PayPal payment flow in the client**
  - Description: implement the redirect to the PayPal approval link and the return handling for success and cancellation, showing a pending state while the webhook confirms.
  - Dependencies: TASK-128, TASK-105
  - Expected result: a sandbox payment completes and the order page reflects the paid state.
  - Status: Not started

- **TASK-130 — Order history and tracking pages**
  - Description: build the order list with status filters, the order detail page, and the tracking timeline.
  - Dependencies: TASK-129, TASK-094, TASK-095
  - Expected result: a customer can review past orders and follow the current one.
  - Status: Not started

- **TASK-131 — Profile and address book pages**
  - Description: build profile view and edit plus address book management with add, edit, delete, and set-default.
  - Dependencies: TASK-130, TASK-080, TASK-056
  - Expected result: profile and address changes persist and are reflected at checkout.
  - Status: Not started

- **TASK-132 — Notifications UI**
  - Description: add the notification list, unread badge, and mark-as-read actions.
  - Dependencies: TASK-131, TASK-115
  - Expected result: placing an order produces a visible notification for the customer.
  - Status: Not started

- **TASK-133 — Client state management and build configuration**
  - Description: decide between plain services with RxJS subjects and NgRx (recommendation to justify: services with subjects, since this app's shared state is small and NgRx adds significant ceremony), and configure the development and production environment files and production build.
  - Dependencies: TASK-132
  - Expected result: a production build succeeds and points at the configured API URL; the decision is documented.
  - Status: Not started

---

## Phase 13 — Angular Dashboard Application

**Objective:** the internal dashboard built on the existing SB Admin template, with permission-driven UI.
**Why here:** it consumes internal identity, catalog, inventory, and order management APIs.
**Template note:** `template/dashboard/startbootstrap-sb-admin-gh-pages` is SB Admin 6.0.2 on Bootstrap
4.5.3, with Pug and SCSS sources under `src/` and compiled pages under `dist/` (index, login, register,
password, tables, charts, 401, 404, 500). Port it into Angular; leave the original folder untouched.

- **TASK-134 — Inspect and inventory the dashboard template**
  - Description: catalogue the SB Admin layout (side navigation, top navigation, content card patterns, data tables, chart pages, error pages), decide whether to consume the prebuilt `dist/` CSS or compile the `src/scss` sources inside Angular, and map each page to a planned Angular route.
  - Dependencies: TASK-001
  - Expected result: a page-to-route mapping table and the SCSS vs prebuilt-CSS decision.
  - Status: Not started

- **TASK-135 — Create the Angular dashboard application**
  - Description: run `ng new` into `frontend/dashboard` with routing and SCSS, as a second application fully separate from the client app.
  - Dependencies: TASK-015, TASK-021, TASK-134
  - Expected result: `ng serve` runs the dashboard on its own port; `template/` is unchanged.
  - Status: Not started

- **TASK-136 — Integrate dashboard template assets**
  - Description: bring in the SB Admin styles, Bootstrap, and icon set, and port the layout markup into the Angular application.
  - Dependencies: TASK-135
  - Expected result: the shell visually matches the original SB Admin layout.
  - Status: Not started

- **TASK-137 — Build the dashboard layout shell**
  - Description: convert the side navigation, top navigation, breadcrumb, and footer into components, rendering navigation from a configuration that declares the permission each item requires.
  - Dependencies: TASK-136
  - Expected result: navigation renders from configuration and hides items the user may not use.
  - Status: Not started

- **TASK-138 — Internal login and session handling**
  - Description: port the template login page, wire it to internal authentication, and store the internal token under a distinct key so client and dashboard sessions can never be confused in the same browser.
  - Dependencies: TASK-137, TASK-043
  - Expected result: an internal user logs in; a customer account is rejected at the dashboard login.
  - Status: Not started

- **TASK-139 — Permission-based guards and directives**
  - Description: implement a route guard checking the permission a route declares plus a structural directive hiding UI elements the user lacks permission for, restating that the UI check is convenience only and the server remains the real authority.
  - Dependencies: TASK-138, TASK-046
  - Expected result: an unauthorized route redirects to the 403 page and the matching menu entry disappears.
  - Status: Not started

- **TASK-140 — Internal user management pages**
  - Description: build listing, creation, editing, activation and deactivation of internal accounts, plus role assignment.
  - Dependencies: TASK-139, TASK-045
  - Expected result: internal accounts are fully manageable from the dashboard.
  - Status: Not started

- **TASK-141 — Role and permission management pages**
  - Description: build role listing and editing, the permission catalogue, and the role-to-permission assignment screen.
  - Dependencies: TASK-140, TASK-044, TASK-045
  - Expected result: changing a role's permissions immediately changes what its members can do.
  - Status: Not started

- **TASK-142 — Catalog management pages**
  - Description: build category tree management and product management with image upload, variants, and publish state, using the template's table and form patterns.
  - Dependencies: TASK-141, TASK-063, TASK-064
  - Expected result: a product created in the dashboard appears in the client shop.
  - Status: Not started

- **TASK-143 — Inventory management pages**
  - Description: build stock listing with low-stock highlighting, manual stock adjustment requiring a reason, and the movement history view.
  - Dependencies: TASK-142, TASK-073, TASK-074
  - Expected result: a stock adjustment changes availability and is recorded in the movement log.
  - Status: Not started

- **TASK-144 — Order management pages**
  - Description: build order search and filtering, order detail, and status advancement with confirmation, respecting the state machine's allowed transitions.
  - Dependencies: TASK-143, TASK-096
  - Expected result: an internal user can process an order from confirmed to delivered; disallowed transitions are not offered.
  - Status: Not started

- **TASK-145 — Audit log viewer**
  - Description: build the audit log screen with filters by actor, action, target, and date range.
  - Dependencies: TASK-144, TASK-049
  - Expected result: administrative actions performed during testing appear in the viewer.
  - Status: Not started

- **TASK-146 — Dashboard build configuration**
  - Description: configure environment files, the production build, and the separate deployment path or host for the dashboard.
  - Dependencies: TASK-145
  - Expected result: a production build succeeds and targets the configured API URL.
  - Status: Not started

---

## Phase 14 — Kafka and Event-Driven Hardening

**Objective:** turn working event flows into reliable ones.
**Why here:** these patterns can only be hardened once real producers and consumers exist.

- **TASK-147 — Standardize the event envelope**
  - Description: define the common envelope (event id, type, version, occurred-at, correlation id, aggregate id, payload) and the schema evolution rule for adding fields without breaking consumers.
  - Dependencies: TASK-008, TASK-107
  - Expected result: every published event conforms to the envelope; the rule is documented.
  - Status: Not started

- **TASK-148 — Outbox pattern and relay**
  - Description: implement the outbox table and publisher in every producing service so the database change and the event publication cannot diverge, and document why dual writes are unsafe.
  - Dependencies: TASK-147, TASK-068, TASK-092
  - Expected result: killing a service mid-publish loses no event; the relay resends on restart.
  - Status: Not started

- **TASK-149 — Idempotent consumers**
  - Description: implement processed-event tracking in every consumer so redelivery is harmless, since Kafka guarantees at-least-once delivery.
  - Dependencies: TASK-148
  - Expected result: manually replaying a topic produces no duplicate side effects.
  - Status: Not started

- **TASK-150 — Consumer groups, partitioning, and ordering**
  - Description: set partition keys where ordering matters (order id for order events, product id for inventory events), size partitions deliberately, and name consumer groups consistently.
  - Dependencies: TASK-149
  - Expected result: events for one aggregate are processed in order even under parallel consumption.
  - Status: Not started

- **TASK-151 — Retry, backoff, and dead-letter topics**
  - Description: configure retry with backoff, distinguish retryable from non-retryable failures, and route exhausted messages to per-topic dead-letter topics with the failure reason attached.
  - Dependencies: TASK-150
  - Expected result: a deliberately poisoned message lands in the dead-letter topic without blocking its partition.
  - Status: Not started

- **TASK-152 — Consumer lag and error monitoring**
  - Description: expose consumer lag and dead-letter depth through actuator metrics and Kafka UI, and define what counts as an alertable condition.
  - Dependencies: TASK-151
  - Expected result: lag and dead-letter growth are observable during load testing.
  - Status: Not started

- **TASK-153 — Finalize event documentation**
  - Description: bring `docs/kafka-events.md` in line with implemented reality: topics, producers, consumers, consumer groups, payload examples, ordering keys, retry policy, and dead-letter behaviour.
  - Dependencies: TASK-152
  - Expected result: the document matches the running system exactly.
  - Status: Not started

- **TASK-154 — Event flow integration tests**
  - Description: write Testcontainers-based tests covering outbox publication, idempotent consumption, ordering, and dead-letter routing.
  - Dependencies: TASK-148, TASK-149, TASK-150, TASK-151
  - Expected result: all event-reliability tests pass.
  - Status: Not started

---

## Phase 15 — Testing

**Objective:** a deliberate, layered test suite rather than scattered ad-hoc tests.
**Why here:** tests are written alongside each phase; this phase consolidates the strategy, fills gaps,
and puts everything in CI.

- **TASK-155 — Define the testing strategy**
  - Description: document the test pyramid for this system, the coverage expectation per layer, naming conventions, and which layer each kind of behaviour belongs in.
  - Dependencies: TASK-011
  - Expected result: `docs/testing.md` with the strategy and conventions.
  - Status: Not started

- **TASK-156 — Service-layer unit tests**
  - Description: cover business logic with JUnit 5 and Mockito across every service, concentrating on pricing, order state transitions, stock arithmetic, and permission resolution.
  - Dependencies: TASK-155
  - Expected result: business rules are covered by fast tests with no infrastructure dependency.
  - Status: Not started

- **TASK-157 — Controller and validation tests**
  - Description: use sliced web tests to verify request validation, HTTP status codes, and the standard error body for each endpoint family.
  - Dependencies: TASK-156
  - Expected result: invalid requests are proven to return 400 with field-level detail.
  - Status: Not started

- **TASK-158 — Database integration tests**
  - Description: use Testcontainers for PostgreSQL and MongoDB to verify migrations, repository queries, constraints, and transaction behaviour against real engines.
  - Dependencies: TASK-157
  - Expected result: schema and query behaviour is verified against the real database, not an in-memory substitute.
  - Status: Not started

- **TASK-159 — Kafka integration tests**
  - Description: test producers and consumers against a Testcontainers broker, including the outbox relay and dead-letter routing.
  - Dependencies: TASK-158, TASK-154
  - Expected result: event flows are verified end to end within a single service boundary.
  - Status: Not started

- **TASK-160 — Redis integration tests**
  - Description: test cache population, TTL expiry, invalidation on events, and refresh-token storage and revocation.
  - Dependencies: TASK-159
  - Expected result: caching and token behaviour is verified against a real Redis.
  - Status: Not started

- **TASK-161 — Security tests**
  - Description: test authentication and authorization failure modes: missing, expired, tampered, and wrong-audience tokens; permission denial; horizontal access attempts across customers; and direct service calls bypassing the gateway.
  - Dependencies: TASK-160, TASK-048
  - Expected result: every negative security case returns the correct status and leaks no data.
  - Status: Not started

- **TASK-162 — API contract tests**
  - Description: verify the gRPC contracts between catalog, inventory, cart, and order, and pin the REST contracts the Angular apps depend on so a breaking change fails a build rather than a page.
  - Dependencies: TASK-161
  - Expected result: a breaking contract change is caught by a failing test.
  - Status: Not started

- **TASK-163 — Continuous integration pipeline**
  - Description: set up CI to build every service, run unit and integration tests, and build both Angular applications on each push.
  - Dependencies: TASK-162
  - Expected result: the pipeline runs green on a clean checkout and fails on an intentionally broken test.
  - Status: Not started

---

## Phase 16 — Docker

**Objective:** every service and both frontends run as containers, orchestrated by one Compose file.
**Why here:** containerization comes after the code is proven to work locally.

- **TASK-164 — Dockerfile per backend service**
  - Description: write a multi-stage Dockerfile per service (Maven build stage, slim JRE 17 runtime stage), running as a non-root user with JVM memory settings suited to containers.
  - Dependencies: TASK-163
  - Expected result: each image builds and the service starts inside its container.
  - Status: Not started

- **TASK-165 — Dockerfiles for the Angular applications**
  - Description: write multi-stage Dockerfiles that build each Angular app and serve the static output from NGINX, including SPA fallback routing so deep links work.
  - Dependencies: TASK-164, TASK-133, TASK-146
  - Expected result: both frontends are served from containers and deep links resolve correctly.
  - Status: Not started

- **TASK-166 — Full-system Compose file**
  - Description: extend Compose to run infrastructure, every microservice, the gateway, and both frontends on one network, with configuration supplied by environment variables.
  - Dependencies: TASK-165
  - Expected result: `docker compose up` brings the entire system up from a clean machine.
  - Status: Not started

- **TASK-167 — Health checks and startup ordering**
  - Description: add container health checks and dependency conditions so services wait for their datastores, plus application-level retry for the cases ordering alone cannot solve.
  - Dependencies: TASK-166
  - Expected result: a cold start succeeds without manual restarts.
  - Status: Not started

- **TASK-168 — Image tagging and registry strategy**
  - Description: define the image naming and version tagging scheme and push to a registry for Kubernetes to consume.
  - Dependencies: TASK-167
  - Expected result: tagged images exist in the registry and are pullable.
  - Status: Not started

- **TASK-169 — Verify the containerized system**
  - Description: run the complete purchase flow against the fully containerized stack.
  - Dependencies: TASK-168
  - Expected result: `docs/docker.md` contains a verified run and troubleshooting notes.
  - Status: Not started

---

## Phase 17 — Kubernetes

**Objective:** deploy the containerized system to a cluster.
**Why here:** Kubernetes manifests reference images that Phase 16 produces.

- **TASK-170 — Namespace and manifest conventions**
  - Description: create the namespace and fix the labelling, naming, and manifest folder conventions under `deploy/k8s`.
  - Dependencies: TASK-169
  - Expected result: conventions documented and the namespace created.
  - Status: Not started

- **TASK-171 — ConfigMaps and Secrets**
  - Description: move all non-secret configuration into ConfigMaps and all credentials into Secrets, keeping real secret values out of the repository.
  - Dependencies: TASK-170
  - Expected result: no plaintext credential is committed; pods read configuration from cluster objects.
  - Status: Not started

- **TASK-172 — Deployments and Services**
  - Description: write a Deployment and a ClusterIP Service per microservice, plus the gateway and both frontends.
  - Dependencies: TASK-171
  - Expected result: all pods reach Running and resolve each other by service DNS name.
  - Status: Not started

- **TASK-173 — Stateful infrastructure**
  - Description: decide how PostgreSQL, MongoDB, Redis, and Kafka run in the cluster (StatefulSets with persistent volumes, operators, or managed services) and justify the choice, noting that self-managing stateful systems is the harder path.
  - Dependencies: TASK-172
  - Expected result: datastores run with persistent storage and survive a pod restart.
  - Status: Blocked — see Q-008

- **TASK-174 — Probes and resource limits**
  - Description: add liveness and readiness probes backed by actuator endpoints, plus resource requests and limits per workload.
  - Dependencies: TASK-173
  - Expected result: a failing pod is restarted and traffic is withheld until readiness passes.
  - Status: Not started

- **TASK-175 — Ingress and TLS**
  - Description: configure the Ingress routing the client app, the dashboard app, and the API paths, with TLS termination.
  - Dependencies: TASK-174
  - Expected result: all three are reachable over HTTPS through the Ingress host.
  - Status: Not started

- **TASK-176 — Horizontal scaling**
  - Description: add HorizontalPodAutoscalers where scaling is meaningful (gateway, catalog, order) and explain why stateful and singleton workloads are excluded.
  - Dependencies: TASK-175
  - Expected result: replica count responds to load during a test run.
  - Status: Not started

- **TASK-177 — Deploy and verify on a local cluster**
  - Description: deploy the full system to minikube or kind and run the purchase flow against it.
  - Dependencies: TASK-176
  - Expected result: `docs/kubernetes.md` contains a verified deployment procedure.
  - Status: Not started

---

## Phase 18 — NGINX

**Objective:** define NGINX's role explicitly and configure it.
**Why here:** it fronts the system that Phases 16 and 17 deploy.

- **TASK-178 — Decide NGINX's role in the architecture**
  - Description: distinguish the three possible roles and choose deliberately: serving the built Angular static files, acting as the edge reverse proxy in front of the API gateway, and acting as the Kubernetes ingress controller. Document how NGINX and Spring Cloud Gateway divide responsibility, so the two do not duplicate each other (NGINX handles transport concerns such as TLS, compression, static assets, and rate limiting; the gateway handles application concerns such as routing, token validation, and per-route policy).
  - Dependencies: TASK-032, TASK-169
  - Expected result: the role split documented in `docs/architecture.md`.
  - Status: Not started

- **TASK-179 — NGINX configuration for the frontends**
  - Description: write the configuration serving each Angular application with SPA history fallback, correct cache headers for hashed assets, and proxying of API paths.
  - Dependencies: TASK-178
  - Expected result: both applications load, deep links work, and API calls proxy correctly.
  - Status: Not started

- **TASK-180 — Edge concerns**
  - Description: configure TLS termination, gzip or brotli compression, security headers, request size limits, and rate limiting on authentication endpoints.
  - Dependencies: TASK-179
  - Expected result: security headers are present and repeated login attempts are throttled.
  - Status: Not started

- **TASK-181 — Verify NGINX in both environments**
  - Description: verify the configuration under Docker Compose and its Ingress equivalent in Kubernetes.
  - Dependencies: TASK-180, TASK-177
  - Expected result: behaviour matches in both environments; differences are documented.
  - Status: Not started

---

## Phase 19 — End-to-End and System Testing

**Objective:** prove the complete business flows work across the whole deployed system.
**Why here:** it requires everything deployed and integrated.

- **TASK-182 — Define the end-to-end scenario catalogue**
  - Description: write the scenarios to be executed, each with preconditions, steps, and expected observable results across every affected service.
  - Dependencies: TASK-181
  - Expected result: `docs/testing.md` section "System scenarios" with a numbered scenario list.
  - Status: Not started

- **TASK-183 — Full purchase flow with Cash on Delivery**
  - Description: execute register, login, browse, search, view product, add to cart, checkout with a hierarchical address, choose COD, create the order, and confirm delivery.
  - Dependencies: TASK-182
  - Expected result: the order reaches DELIVERED, stock is decremented once, and the customer received notifications at each step.
  - Status: Not started

- **TASK-184 — Full purchase flow with PayPal**
  - Description: execute the same flow paying through the PayPal sandbox, including approval, capture, and webhook confirmation.
  - Dependencies: TASK-183
  - Expected result: the order reaches PAID through the webhook path with the payment and its transactions recorded.
  - Status: Not started

- **TASK-185 — Verify cross-service side effects**
  - Description: after each flow, verify inventory movements, order status history, payment transactions, notifications, and audit records are consistent with each other.
  - Dependencies: TASK-184
  - Expected result: no orphaned reservation, no missing history row, no duplicated notification.
  - Status: Not started

- **TASK-186 — Dashboard administrative flows**
  - Description: execute internal login, role and permission changes, product and category management, stock adjustment, and order processing, verifying permission enforcement throughout.
  - Dependencies: TASK-185
  - Expected result: administrative flows work and every sensitive action is audited.
  - Status: Not started

- **TASK-187 — Failure and compensation scenarios**
  - Description: deliberately trigger out-of-stock checkout, payment failure, payment timeout, customer cancellation, and a service being down mid-saga.
  - Dependencies: TASK-186
  - Expected result: every failure ends in a consistent state with compensations applied and the customer informed.
  - Status: Not started

- **TASK-188 — Performance smoke test**
  - Description: run a modest load test on browsing, search, and checkout to find obvious bottlenecks and confirm caching actually helps.
  - Dependencies: TASK-187
  - Expected result: baseline latency and throughput numbers recorded, with any bottleneck noted for follow-up.
  - Status: Not started

---

## Phase 20 — Final Review and Documentation

**Objective:** leave the project understandable and reproducible by someone else.
**Why here:** documentation is finalized once the system's behaviour is settled.

- **TASK-189 — Finalize architecture documentation**
  - Description: update `docs/architecture.md` to match the built system: services, responsibilities, communication, dependencies, and every architectural decision with its reasoning.
  - Dependencies: TASK-188
  - Expected result: a newcomer can understand the system from this document alone.
  - Status: Not started

- **TASK-190 — Finalize database documentation**
  - Description: update `docs/database-design.md` with the final schemas, ownership, engine choices, indexes, and constraints as actually implemented.
  - Dependencies: TASK-189
  - Expected result: the document matches the migrations exactly.
  - Status: Not started

- **TASK-191 — API documentation**
  - Description: publish OpenAPI documentation per service, aggregate it at the gateway, and document the gRPC contracts alongside it.
  - Dependencies: TASK-190
  - Expected result: browsable API documentation covering every public and internal endpoint.
  - Status: Not started

- **TASK-192 — Authentication and authorization documentation**
  - Description: finalize `docs/authentication.md`, including the domain separation, token strategy, permission model, and service-to-service authentication as implemented.
  - Dependencies: TASK-191
  - Expected result: the security model is fully described and matches the code.
  - Status: Not started

- **TASK-193 — Operational documentation**
  - Description: finalize the local development, Docker, Kubernetes, and deployment guides so a clean machine can reach a running system by following them.
  - Dependencies: TASK-192
  - Expected result: the guides are validated by following them on a clean environment.
  - Status: Not started

- **TASK-194 — Final code review against the coding rules**
  - Description: review every service against the stated rules: DTOs at API boundaries, input validation, centralized exception handling, no hard-coded secrets, meaningful naming, SOLID and clean-code adherence, and no unnecessary frameworks.
  - Dependencies: TASK-193
  - Expected result: a review checklist with findings, and the fixes applied.
  - Status: Not started

- **TASK-195 — Project retrospective and backlog**
  - Description: record what was deferred (optional services, features consciously left out), known limitations, and the recommended next steps.
  - Dependencies: TASK-194
  - Expected result: a retrospective section with a prioritized follow-up backlog.
  - Status: Not started

- **TASK-196 — Per-product currency with single-currency carts**
  - Description: add `currency` to `product_variants` so the dashboard sets a currency per product; enforce that all variants of one product share it; add `currency` to the Redis cart and refuse items priced in a different currency; carry per-variant currency in `ProductCreated` / `ProductUpdated`; add `{currency}` to listing cache keys. No conversion and no exchange rates — a cart, order and payment each hold exactly one currency.
  - Dependencies: TASK-006, TASK-008, TASK-009
  - Expected result: currency selectable per product on the dashboard; a cart refuses mixed currencies; `orders.currency` and `payments.currency` inherit from the cart.
  - Status: Done (2026-09-22) — design only; implementation lands in Phase 6 and Phase 8
  
- **TASK-197 — Service token issuance and the client registry**
  - Description: build the client-credentials mechanism `authentication.md` decided in TASK-048 and deliberately deferred to its first consumer. Add a `service_clients` table to `internal-identity-service` (client id, hashed secret, display name, allowed scopes, status, timestamps) — `database-design.md` defines none of this today — plus an issuance endpoint returning a token with `aud: ministore-internal` and `sub: svc:<name>`, a caller-side component that obtains and auto-renews it ahead of the 10-minute expiry, and a documented scheme for storing and rotating secrets without putting them in the repository. Design the registry against `cart-service` → `catalog-service` as the first real caller rather than guessing scopes. Append the schema and reasoning to `docs/database-design.md` and `docs/authentication.md`.
  - Dependencies: TASK-043, TASK-048, TASK-006
  - Expected result: `cart-service` calls `catalog-service`'s `ProductLookup` over gRPC with its own token and succeeds; the same call without a token still returns UNAUTHENTICATED; a guest cart works, because the token belongs to the service and not the shopper; the token auto-renews without a restart.
  - Status: All three stages built and tested (2026-10-26) — registry, issuance, dual-audience acceptance, scope enforcement and the renewing client. **Expected result not literally met:** `cart-service` has no endpoint that triggers a cart render until TASK-084, so the end-to-end call is proven in two halves (in-process tests for the caller, live wire checks for the server) rather than by one run. See Change Log v7.6, v7.8 and v7.9

- **TASK-198 — Fix the flaky signature-tamper test**
  - Description: `InternalSecurityTest.aTamperedSignatureIsRejected` fails roughly one run in four, nondeterministically, because `tamper()` flips the **last** base64url character of the signature. A 2048-bit RSA signature is 256 bytes, and `256 mod 3 == 1`, so the final base64 group encodes one byte (8 bits) across two characters (12 bits) — the last character therefore carries only 2 significant bits plus 4 bits that are required to be zero. Only `A`, `Q`, `g` and `w` are reachable in that position. The helper maps `'A' -> 'B'`, and `A` and `B` differ *solely* in those four non-significant bits, so the tampered token decodes to a byte-identical signature, verification succeeds and the endpoint returns 200 instead of 401. The failure occurs exactly when the final signature byte's low two bits are `00`, a 1-in-4 chance, re-rolled every run because `AbstractIntegrationTest` generates a fresh RSA pair per JVM. Fix by tampering the **first** signature character, whose six bits are all significant.
  - Dependencies: none
  - Expected result: the test fails for a tampered signature and passes for a valid one on every run, not three runs in four; demonstrated by repeated runs, since a single green run proves nothing about a probabilistic failure.
  - Status: Done (2026-10-25) — see Change Log v7.7

- **TASK-199 — Extract the gRPC protos into a shared contracts module**
  - Description: `product_lookup.proto` now exists twice, byte-identical, in `catalog-service/src/main/proto` and `cart-service/src/main/proto`, each generating its own stubs. Duplication was chosen deliberately in TASK-197 Stage 3 — see Change Log v7.9 — because the alternative meant refactoring both `catalog-service` and `inventory-service` inside a task about cart. Two copies of a wire contract can drift, and protobuf's tolerance means compatible drift is silent while incompatible drift fails at runtime rather than at compile time. Create a `services/contracts` module holding every `.proto`, generating stubs once, depended on by both the owning server and every client; remove the per-service `protobuf-maven-plugin` configuration from `catalog-service`, `inventory-service` and `cart-service`. The trigger for doing this is a **second** client needing a proto that already exists elsewhere, following the same rule the test-fixture duplication uses: extract when two consumers need the same non-trivial thing, not when the first one does.
  - Dependencies: TASK-197
  - Expected result: exactly one copy of each `.proto` in the repository; `catalog-service` and `cart-service` both compile against the same generated classes; the existing gRPC tests and the live `ProductLookup` call behave identically.
  - Status: Done (2026-10-26) — see Change Log v8.2. Pulled forward ahead of TASK-085, which would otherwise have added a fourth proto copy

- **TASK-200 — Extract the service-token client into `common`**
  - Description: `ServiceTokenClient`, `ServiceTokenProperties`, `ServiceTokenRequest` and `ServiceTokenResponse` live in `cart-service`, where TASK-197 Stage 3 built them for the project's first machine-to-machine caller. `order-service` becomes the second in TASK-091 and `payment-service` the third in Phase 10, so the same extract-at-two rule TASK-199 applied to the protos applies here: extract when a second consumer needs the same non-trivial thing, not when the first one does. **Five classes move, not four** — `ServiceTokenClient` throws `UpstreamUnavailableException`, which lived in `cart-service`, and `common` cannot reference `com.ministore.cart`. The move is right independently: "an upstream was unreachable" is as generic as the `BadRequestException`, `ConflictException` and `ResourceNotFoundException` already beside it, and `order-service` needs the same 503 for all four of its upstreams. **Two shape changes are forced.** The `@Component` must go — a service's `@SpringBootApplication` component-scans its own package, not `com.ministore.common`, so an annotated class there is never found; it becomes a plain `public final class` each consumer declares as a `@Bean`, exactly as `AnyAudienceValidator` already is, and `@EnableConfigurationProperties` becomes necessary for the same reason, since `@ConfigurationPropertiesScan` does not reach outside the application's own package. And the constructor must take a **pre-built `RestClient`** rather than `RestClient.Builder`: the injectable `Builder` *bean* requires `spring-boot-starter-restclient`, while the static `RestClient.builder()` does not, so putting that starter in `common` would hand it to all eleven services including `api-gateway` and `notification-service`, which will never issue a token. A static `withDefaultTransport` keeps the 5s read timeout in `common` as policy rather than a decision each consumer re-makes, leaving the consumer's `@Bean` one line. **`ServiceTokenFlowTest` stays in `cart-service`** — it constructs `ProductLookupClient` and the generated gRPC stubs, and `common` must not depend on `contracts`, since that would put protobuf on all eleven classpaths. Only its imports change. `cart-service`'s now-unused `spring-boot-starter-restclient` is removed with it.
  - Dependencies: TASK-197
  - Expected result: one copy of the client in the repository; `cart-service`'s suite passes unchanged, including `ServiceTokenFlowTest`; the whole reactor still builds.
  - Status: Done (2026-10-28) — see Change Log v9.5. Five classes moved, cart-service's 60 tests pass unchanged, all twelve reactor modules SUCCESS

---

## Open Questions (blocking decisions)

These block the tasks noted above. Each needs an answer before that task can be implemented, because
guessing would mean building a structure that later has to be torn out.

- **Q-001 — Scope of optional services (blocks TASK-003, TASK-066)**
  - Question: are product reviews/ratings in scope for the first build, and should search stay inside catalog (PostgreSQL full-text) or become a separate search-service with Elasticsearch?
  - Why it matters: reviews are listed as a functional requirement but no service is assigned to them, and a separate search service adds a whole extra datastore, sync pipeline, and failure mode.
  - Recommendation: implement reviews inside catalog-service first; use PostgreSQL full-text search and extract a search-service only if relevance or faceting demands it.
  - Resolved: 2026-09-22 (v1.3) — reviews inside catalog-service; PostgreSQL full-text search. See `docs/architecture.md`.

- **Q-002 — Service discovery and configuration (blocks TASK-033)**
  - Question: should Eureka and Spring Cloud Config be used, or is Docker Compose DNS plus Kubernetes DNS with ConfigMaps sufficient?
  - Why it matters: the plan says to propose discovery only where genuinely needed; adding Eureka means an extra service to run, secure, and deploy.
  - Recommendation: skip both initially; revisit if dynamic scaling with client-side load balancing becomes a requirement.
  - Resolved: 2026-09-23 (TASK-033) — no service registry and no config server; platform DNS plus environment variables. See `docs/architecture.md`.

- **Q-003 — Service-to-service authentication (blocks TASK-048)**
  - Question: propagate the end-user JWT between services, issue dedicated service tokens, or rely on network isolation inside the cluster?
  - Why it matters: it changes every internal client, the gRPC interceptors, and the security test suite.
  - Recommendation: propagate the user token for user-initiated calls and use a service token for event-driven and background work.
  - Resolved: 2026-09-21 (v1.2) — propagate the user token for user-initiated calls, dedicated service token for event-driven work. See `docs/authentication.md`.

- **Q-004 — Owner of administrative address data (blocks TASK-051)**
  - Question: does the country/province/district/ward hierarchy live in customer-service or in its own address-service?
  - Why it matters: order and shipping may need the hierarchy too, and moving owned data between services later is expensive.
  - Recommendation: keep it in customer-service and snapshot the resolved address text into each order, so order-service never needs to query it.
  - Resolved: 2026-09-19 (v1.1) — a dedicated `address-service`, **not** customer-service as recommended above. See `docs/architecture.md` and Change Log v4.2.

- **Q-005 — Catalog datastore (blocks TASK-059)**
  - Question: PostgreSQL, MongoDB, or a hybrid for catalog?
  - Why it matters: it determines the entire catalog persistence layer and how variants are modelled.
  - Recommendation: PostgreSQL for the relational core with JSONB for variable variant attributes; this still exercises MongoDB elsewhere (notifications, and optionally reviews).
  - Resolved: 2026-09-19 (v1.1) — PostgreSQL with JSONB and a GIN index on `product_variants.attributes`. See `docs/database-design.md` lines 62-64 and 594.

- **Q-006 — Cart datastore (blocks TASK-083)**
  - Question: Redis, MongoDB, or PostgreSQL for carts, and how long must a guest cart survive?
  - Why it matters: it decides durability guarantees and whether an abandoned cart can be recovered.
  - Recommendation: Redis with TTL for guest carts, a durable store for logged-in carts, merged at login.
  - Resolved: 2026-09-19 (v1.1) — Redis carts with TTL, PostgreSQL wishlists. Two Redis instances per v1.7; see `docs/caching.md`.

- **Q-007 — PayPal sandbox credentials (blocks TASK-104)**
  - Question: do you already have a PayPal developer account and sandbox application, and which currency should the store use?
  - Why it matters: the payment integration cannot be tested without sandbox credentials, and currency affects amount formatting and order totals throughout.
  - Recommendation: create a sandbox app early, before Phase 10 begins.

- **Q-008 — Stateful workloads in Kubernetes (blocks TASK-173)**
  - Question: run PostgreSQL, MongoDB, Redis, and Kafka inside the cluster, or point at managed/external instances?
  - Why it matters: self-managing stateful systems in Kubernetes is substantially harder than running the stateless services.
  - Recommendation: in-cluster StatefulSets for a learning deployment; managed services for anything production-facing.

Additional non-blocking inputs worth confirming early: target currency and locale, whether the store
ships internationally or only within one country, and whether email delivery must work for real or a
local mail catcher is sufficient.

---

## Change Log

Append every change here. Never edit or delete an entry above; supersede it with a new entry.

| Date | Version | Change | Affected IDs |
|---|---|---|---|
| 2026-09-15 | v1.0 | Initial task list created from `implementation_plan.md`; 195 tasks across Phases 0-20; 8 blocking questions raised (Q-001 to Q-008). | TASK-001 - TASK-195 |
| 2026-09-19 | v1.1 | UPDATE to TASK-002: Q-004 resolved in favour of a dedicated `address-service`, making eleven baseline services rather than ten. Q-005 resolved as PostgreSQL + JSONB; Q-006 as Redis carts with PostgreSQL wishlists. TASK-051 is resolved by the same decision and is no longer blocked. | TASK-002, TASK-005, TASK-051, Q-004, Q-005, Q-006 |
| 2026-09-21 | v1.2 | UPDATE to TASK-006: TASK-007 adds `internal_refresh_tokens` to `internal-identity-service`, making 34 tables rather than the 33 originally approved. Q-003 resolved — user token propagated for user-initiated calls, dedicated service token for event-driven and background work; TASK-048 unblocked. Token validation confirmed at the gateway and again in each service. | TASK-006, TASK-007, TASK-048, Q-003 |
| 2026-09-22 | v1.3 | UPDATE to TASK-006: TASK-003 resolves Q-001 — reviews are accepted into `catalog-service` rather than a dedicated `review-service`, adding `product_reviews` plus denormalized `average_rating` and `review_count` on `products`, making 35 tables. Search stays in `catalog-service` on PostgreSQL full-text; `search-service`, `shipping-service` and `promotion-service` deferred with reversal triggers; `configuration-service` rejected. | TASK-003, TASK-006, Q-001 |
| 2026-09-22 | v1.4 | UPDATE to TASK-006: TASK-011 removes `outbox_events` from `internal-identity-service` — it publishes no event, and TASK-006 forbids tables no requirement needs. Table total unchanged at 35 since `outbox_events` is shared. Stale `Blocked` statuses corrected on TASK-048 (Q-003 resolved) and TASK-066 (Q-001 resolved). Category tree cache invalidated by direct eviction rather than a new event. Phase 0 complete. | TASK-006, TASK-011, TASK-048, TASK-066 |
| 2026-09-22 | v1.5 | NEW TASK-196 and UPDATE to TASK-006, TASK-008, TASK-009: currency becomes a per-product attribute set on the dashboard rather than a single store-wide setting. `product_variants` gains `currency`; the Redis cart gains `currency` and refuses mixed-currency items; `ProductCreated` / `ProductUpdated` carry currency per variant; listing cache keys gain `{currency}`. No conversion or exchange rates — PayPal settles one currency per transaction. Answers the currency half of Q-007. | TASK-196, TASK-006, TASK-008, TASK-009, Q-007 |
| 2026-09-22 | v1.6 | UPDATE to TASK-019, TASK-020, TASK-021: monorepo adopted and recorded in `docs/architecture.md`. TASK-020 was completed ahead of sequence on 2026-09-15 — the repository was initialized, `.gitignore` added, and the `main` plus `feature/*` strategy adopted before Phase 2 was formally reached. Folder skeleton created per TASK-021 using `deploy/k8s` and `deploy/nginx` as specified. CLARIFICATION to TASK-025: the `docs/` files are complete Phase 0 documents, not the titled-but-empty stubs the task anticipated; only the root `README.md` remains outstanding. | TASK-019, TASK-020, TASK-021, TASK-025 |
| 2026-09-23 | v1.7 | CLARIFICATION to TASK-028: implemented as two Redis instances rather than one, per the Q-006 decision recorded in `docs/caching.md`. `redis-cache` runs `allkeys-lru` with no persistence; `redis-state` runs `noeviction` with AOF `appendfsync everysec`. `maxmemory-policy` is per-instance, so a single Redis could not serve both. Also resolves the persistence question left open in `caching.md`. | TASK-028, TASK-009, Q-006 |
| 2026-09-23 | v1.8 | CLARIFICATION to TASK-032: the gateway skeleton ships with CORS for both Angular origins, the shared error handler, and correlation-ID propagation, but **no routes or route timeouts** — no downstream service exists to route to. Routes and their timeouts are added per service from Phase 4 onward. Also records that `common` places Spring Security on the classpath, so `SecurityConfig` permitting all requests is required for the skeleton to return 404 rather than 401; TASK-047 and TASK-048 replace it. Gateway listens on 8090, not the conventional 8080, which is permanently occupied by Jenkins on this machine. | TASK-032, TASK-047, TASK-048 |
| 2026-09-23 | v1.9 | CLARIFICATION to TASK-034: the observability baseline covers structured logging with correlation IDs, inbound and outbound HTTP propagation, and actuator health/info, all shipped from `common` so every service inherits them. gRPC and Kafka propagation are deferred — no gRPC or Kafka client code exists yet, and adding `spring-kafka` to `common` would force it on all eleven services. The Kafka envelope already carries `correlationId` per `kafka-events.md`; wiring lands with the first producer in Phase 14. Tracing across services cannot be demonstrated until a second service exists. | TASK-034, TASK-023, TASK-032 |
| 2026-09-23 | v2.0 | CLARIFICATION to TASK-035: the containerized half of the smoke test uses throwaway containers joined to `ministore_default`, since no service runs in a container until Phase 16. This proves the same network path a real service will use — name resolution with no registry, validating the TASK-033 decision in practice. All five backing services verified reachable by service name from a container, and on localhost from the host. | TASK-035, TASK-033 |
| 2026-09-23 | v2.1 | NOTE for TASK-037 and every later service: Spring Boot 4 split auto-configuration into per-technology modules. `flyway-core` alone puts the library on the classpath but not its auto-configuration, so `spring.flyway.*` is read by nobody and migrations silently never run — no error, just absence. Use `spring-boot-starter-flyway` plus `flyway-database-postgresql`. The same pattern applies to other optional technologies. | TASK-037 |
| 2026-09-24 | v2.2 | CLARIFICATION to TASK-038: the endpoint is `POST /api/v1/auth/customers/register`, not `/auth/customers/register` as written — the `/api/v1` base path was fixed later by TASK-024. Also notes two major-version renames in the Spring Boot 4.1 stack: Spring Framework 7 replaced `HttpHeaders.containsKey` with `containsHeader`, and Jackson 3 moved from `com.fasterxml.jackson` to `tools.jackson` with unchecked exceptions. Online examples written for the previous majors will not compile. | TASK-038, TASK-024, TASK-034 |
| 2026-09-24 | v2.3 | CLARIFICATION to TASK-039: the endpoint is `POST /api/v1/auth/customers/login` per TASK-024's base path. Signing keys are RSA PKCS#8 PEM files loaded from absolute paths given by environment variables, git-ignored under `infra/keys/`; `spring-boot:run` sets the working directory to the module folder, so relative paths do not resolve. Records a defect found in testing: `@Transactional` rolls back on any unchecked exception, so `recordFailedLogin()` was discarded when `InvalidCredentialsException` propagated and accounts could never lock. Fixed with `noRollbackFor`. The API looked correct throughout — only the database showed it. | TASK-039, TASK-024, TASK-007 |
| 2026-09-24 | v2.4 | CLARIFICATION to TASK-040: refresh tokens are stored in PostgreSQL, not Redis as the task describes. `database-design.md` assigns `refresh_tokens` to `customer-auth-service` on PostgreSQL, `authentication.md` requires `replaced_by` and `revoked_at` for the rotation chain, and `caching.md` already recorded that TASK-007 superseded the Redis idea so tokens stay revocable and durable. The dependency on TASK-028 is therefore not material. Endpoints are `POST /api/v1/auth/customers/refresh` and `/logout` per TASK-024. `noRollbackFor` is required on refresh as well: without it the chain revocation triggered by reuse detection rolls back with the 401, detecting theft and doing nothing about it. | TASK-040, TASK-007, TASK-009, TASK-024 |
| 2026-09-24 | v2.5 | NOTE for TASK-041: `internal-identity-service` runs on port 8092 and connects as `internal_identity_user` to `ministore_internal_identity`. Cross-domain isolation verified — that role is refused CONNECT to `ministore_customer_auth`, so the two account domains are separated at the database level rather than by application logic. Flyway and the RBAC schema arrive in TASK-042; the service's own RSA key pair in TASK-043. | TASK-041, TASK-026 |
| 2026-09-24 | v2.6 | CLARIFICATION to TASK-043: login also enforces `must_change_password`, which the TASK-042 bootstrap runner sets on the seeded administrator. Without enforcement the flag is decorative and the bootstrap password keeps working indefinitely — reintroducing exactly the long-lived known credential the runner exists to avoid. When credentials are correct and the flag is set, login issues a short-lived token scoped to the password-change endpoint alone, never a normal dashboard token. TASK-043 therefore also delivers `POST /api/v1/auth/internal/password`, mirroring the customer domain's path convention, which rehashes at BCrypt cost 12, clears the flag, and revokes every refresh token for that account. The check belongs between password verification and token issuance — the only point at which a valid credential can still be refused a usable token. | TASK-043, TASK-042 |
| 2026-09-24 | v2.7 | CLARIFICATION to TASK-043: TASK-043 also delivers internal refresh rotation, reuse detection and logout, mirroring TASK-040 in the customer domain. Phase 4 assigns these to no task, yet `internal_refresh_tokens` already carries `replaced_by` and `revoked_at` for exactly this purpose, and TASK-050 expects refresh and logout among its integration tests. Without them a dashboard session would die after a single 15-minute access token. Internal refresh tokens live 12 hours per `authentication.md`, not the customer domain's 30 days — privileged accounts, roughly one work shift. | TASK-043, TASK-040, TASK-050 |
| 2026-09-25 | v2.8 | CLARIFICATION to TASK-043: the access token's audience is `ministore-dashboard`, not the `internal` written in the task description. `authentication.md` fixes three distinct audiences — `ministore-storefront`, `ministore-dashboard` and `ministore-internal` — and `internal` would read as the service-token audience that neither Angular app can obtain. Issuer is `https://auth.ministore.local/internal`; the domain separation is enforced by a dedicated RSA key pair, verified by a customer public key failing to validate an internal token's signature. | TASK-043, TASK-007 |
| 2026-09-25 | v2.9 | CLARIFICATION to TASK-044 and TASK-046: TASK-044 also wires the resource-server filter chain and permission-based method security into `internal-identity-service`, because its own text requires role endpoints "guarded by the corresponding permissions" and no earlier task provides a guard — the `JwtDecoder` added by TASK-043 is used directly by `PasswordChangeService` and is not part of the security chain. TASK-046 accordingly becomes the rollout and verification task: extending the pattern to the other dashboard services and proving that a missing permission returns 403 while the same call succeeds once granted. | TASK-044, TASK-046, TASK-043 |
| 2026-09-25 | v3.0 | CLARIFICATION to TASK-042 and TASK-043: the minimum internal password length is configuration, `ministore.auth.password-min-length`, defaulting to 12 and overridable per environment; local development sets 3 for testing convenience. Enforced in `PasswordChangeService` and `BootstrapAdminRunner` rather than by `@Size` on the DTO, because Bean Validation requires a compile-time constant and so cannot express a configurable bound. The committed `.env.example` keeps 12 so a copied configuration inherits the strong policy rather than the test override. | TASK-042, TASK-043 |
| 2026-09-25 | v3.1 | CLARIFICATION to TASK-045: TASK-045 also delivers internal account management — create, read, update and status change — guarded by the seeded `user:create`, `user:read` and `user:update` permissions. No task in Phase 4 creates internal accounts, yet TASK-045 assigns roles to them, and TASK-044's `ROLE_IN_USE` and TASK-046's 403 check both require a second account holding fewer permissions than the bootstrap administrator. Permission management is **listing only**: a permission row grants nothing unless a compile-time `@PreAuthorize` names it, so new permissions arrive by migration alongside the code that checks them, and `creation` is dropped from the original description. | TASK-045, TASK-044, TASK-046 |
| 2026-09-25 | v3.2 | DEFECT fix in `common`: `GlobalExceptionHandler` returned 500 `INTERNAL_ERROR` for any unparseable request body — malformed JSON, a wrong field type, an unknown enum value — because it does not extend `ResponseEntityExceptionHandler` and its catch-all `@ExceptionHandler(Exception.class)` claimed `HttpMessageNotReadableException` first. A client error was reported as a server error and logged at ERROR with a stack trace. Now 400 `MALFORMED_REQUEST`, logged at WARN. The parser's message is logged but not returned, since it can echo the submitted payload. Affects every service depending on `common`. | TASK-030, TASK-045 |
| 2026-09-25 | v3.3 | DEFECT fix across `common`, `customer-auth-service` and `internal-identity-service`: every `citext` comparison issued through JPA was case-sensitive, so the column type did nothing for queries and worked only inside the unique index. `pg_cast` defines `citext -> varchar` as implicit but `varchar -> citext` as assignment-only, so PostgreSQL resolves `citext_column = varchar_parameter` by casting the column down to varchar; JDBC sends every Java String as typed varchar. Consequences: a customer who registered with any capital letter in their email could not log in with different casing, and both `existsByEmail` pre-checks missed case-different duplicates, surfacing as 500 from the unique index. Fixed with `CAST(:email AS citext)` in the affected queries, which keeps the unique index usable. `GlobalExceptionHandler` now maps `DataIntegrityViolationException` to 409 `CONSTRAINT_VIOLATION`, so a constraint refusal is never a 500 even when a pre-check misses or two concurrent requests race it. Earlier verification missed this because `psql` was used with untyped literals, which resolve to `citext` and compare case-insensitively. | TASK-006, TASK-030, TASK-038, TASK-039, TASK-045 |
| 2026-09-25 | v3.4 | DEFECT fix in `common`, superseding the narrower fix recorded as v3.2: `GlobalExceptionHandler` now extends `ResponseEntityExceptionHandler`. It previously did not, so Spring MVC's own exceptions were claimed by its catch-all `@ExceptionHandler(Exception.class)` and returned 500 — a missing permission, a malformed path variable, an unsupported method and an unsupported media type all reported as server errors and logged at ERROR with stack traces. A `@PreAuthorize` denial was among them, so TASK-046's "403 when the permission is missing" was unobservable. The `ErrorResponse` shape is preserved by overriding `handleExceptionInternal` and `handleMethodArgumentNotValid`; the hand-written handlers for `NoHandlerFoundException`, `HttpMessageNotReadableException` and `MethodArgumentNotValidException` were removed, because declaring an exception type the parent already declares fails startup with an ambiguous-handler error. `AccessDeniedException` maps to 403 `ACCESS_DENIED` and `DataIntegrityViolationException` to 409 `CONSTRAINT_VIOLATION`; the latter required adding `spring-tx` to `common`, which `api-gateway` inherits unused. | TASK-030, TASK-044, TASK-045, TASK-046 |
| 2026-09-25 | v3.5 | CLARIFICATION to TASK-046: no code was required. The mechanism — resource-server filter chain, `perms`-to-authority conversion and `@PreAuthorize` — landed in TASK-044 per v2.9, and `common` extending `ResponseEntityExceptionHandler` per v3.4 is what made a denial return 403 rather than 500. An audit confirms all 15 dashboard endpoints declare a permission: 7 on `RoleController` (`role:create/read/update/delete`), 7 on `InternalUserController` (`user:create/read/update`), 1 on `PermissionController` (`role:read`, since no `permission:*` exists and the list serves the role editor). The 4 `InternalAuthController` endpoints are deliberately exempt — `login`, `refresh` and `logout` are `permitAll` because they are how a token is obtained, and `password` is guarded by the `typ=password_change` check in `PasswordChangeService` because its caller has no roles by definition. Expected result verified in both directions: an account holding only `order:read` and `customer:read` receives 403 from `GET /api/v1/internal/roles`; after `role:read` is granted to its role, a **newly issued** token receives 200 while the token issued before the grant still receives 403, confirming that permissions travel in the token and a grant reaches a live session only at its next token — at most one 15-minute access-token lifetime. Rolling the pattern out to other dashboard services is not deferred but vacuous: no other dashboard service exists yet. TASK-063 is the first that will need the same `SecurityConfig`, at which point the converter and filter chain should move into `common` rather than be copied. | TASK-046, TASK-044, TASK-063 |
| 2026-09-28 | v3.6 | CLARIFICATION to TASK-047: the gateway routes the paths the services actually expose — `/api/v1/auth/customers/**` to customer-auth-service, and `/api/v1/auth/internal/**` plus `/api/v1/internal/**` to internal-identity-service — rather than the `/api/customer/**` and `/api/internal/**` prefixes in the task description, which were written before any endpoint existed and conflict with the paths v2.2 and v2.3 pinned. No path rewriting, so a request has one path at the gateway and at the service, keeping logs and correlation IDs comparable. The gateway loads both issuers' **public** keys from the PEM files already referenced in `.env` rather than from a JWKS endpoint: no service exposes one, public keys are not secrets, and a JWKS advertising a `kid` different from the thumbprint-derived one `NimbusJwtEncoder` already stamps would fail verification outright. JWKS and key rotation stay with Phase 16–17, which `authentication.md` already owns. Two `SecurityFilterChain` beans with distinct `securityMatcher`s select the decoder by route family, so a customer token on an internal route fails signature verification before any claim is read. | TASK-047, TASK-007, TASK-032 |
| 2026-09-28 | v3.7 | CLARIFICATION to TASK-049: each service owns its own `audit_logs` table, written in the same local transaction as the change it describes. That is what makes "exactly one record" a guarantee rather than best effort — a Kafka fan-out to a central store is at-least-once and would need a dedup key and an idempotent consumer, and nothing consumes Kafka until Phase 7. Accepted cost: no single query spanning services; reversal trigger is needing one, at which point the local table becomes the outbox for a central reader. `audit_logs` living in internal-identity-service was incidental to TASK-042 and is now deliberate. Scope is internal-identity's own operations: role and permission changes, account create/update/status, role assignment, password change, and both login outcomes — `internal_users.last_login_at` is overwritten on every login and cannot answer when someone signed in historically. The schema has no `outcome` column, so outcome is encoded in `action` (`LOGIN_SUCCEEDED`, `LOGIN_FAILED`), avoiding a migration. Product, price and order-status auditing named in the task description waits on catalog-service and order-service, which do not exist. | TASK-049, TASK-042, TASK-006 |
| 2026-09-28 | v3.8 | CLARIFICATION to TASK-048: the expected result — an internal endpoint rejecting an unauthenticated direct call — was already satisfied by TASK-047's per-service validation, and was verified against a running service for no token, a customer token, a malformed token and forged `X-User-*` headers, all 401, with a valid internal token 200. Q-003 decided the mechanism in TASK-007, so TASK-048's remaining work is the trade-off comparison now in `authentication.md` v1.1, including the rejection of network-level trust. One defect closed: the gateway now strips every inbound `X-User-*` header, which `authentication.md` has promised since TASK-007 and nothing implemented — harmless today because no service reads them, but a trap for the first that does. One finding recorded rather than fixed: `X-Forwarded-For` is forgeable on a direct call and lands verbatim in `audit_logs` (`203.0.113.99` was recorded), while the same header sent through the gateway is replaced (`127.0.0.1`). Authentication is independent of network position; attribution is not. The remedy is a NetworkPolicy admitting service ports only from the gateway, which belongs with Phase 17. Client-credentials service-token issuance is deferred to its first consumer, `cart-service` → `catalog-service` in Phase 8: no `service_clients` table or secret-storage scheme exists in `database-design.md`, and scopes cannot be chosen without a caller. | TASK-048, TASK-007, TASK-047, TASK-049 |
| 2026-09-29 | v3.9 | CLARIFICATION to TASK-050: the suite uses Testcontainers against real PostgreSQL rather than H2 or mocks, because every defect Phase 4 uncovered was invisible without it — the citext cast direction, `INET` refusing a varchar parameter, `noRollbackFor` discarding the lockout counter, JSONB double-encoding. H2 has neither `citext` nor `inet`, so those tests would pass while production stayed broken. Tests are deliberately **not** `@Transactional`: `login()` depends on `noRollbackFor` to keep the lockout counter written when it throws, and an outer test transaction would hide that, passing with or without the fix. Each service starts one container in a static initializer and never stops it — `@Container` stops it per class while Spring caches the context across classes, so the second class inherits a pool pointing at a dead container. The RSA pair is generated per run rather than committed, because `.gitignore` excludes `*.pem` and a committed test key would be absent in CI. Boot 4's per-technology autoconfiguration split applies to testing too: `@AutoConfigureMockMvc` needs `spring-boot-webmvc-test` and MockMvc only sees the security filter chain with `spring-boot-security-test` — the third instance of this pattern after `spring-boot-starter-flyway` (v2.1) and `spring-tx` (v3.3). 34 tests: 24 for internal-identity, 10 for customer-auth. Gateway routing is not covered, since testing an accepted proxied request needs a downstream stub; recorded rather than deferred silently. `mvnw` needed `git update-index --chmod=+x` — Windows stores no executable bit, so `./mvnw` failed on the Linux runner. | TASK-050, TASK-030, TASK-037, TASK-039, TASK-045 |
| 2026-09-29 | v4.0 | NOTE on local workflow: `start-all.sh` and `stop-all.sh` start and stop the whole local stack in one command. `start-all.sh` loads `infra/.env`, brings up the containers, waits for PostgreSQL, runs `./mvnw -DskipTests install` so `common` is current in `~/.m2`, frees each service port, launches the services in the background with logs under `logs/`, and polls `/actuator/health` until each answers. Freeing the ports first is the point: `spring-boot:run` forks a child JVM that `Ctrl+C` does not reliably kill on Windows, and twice during Phase 4 a code change appeared to have no effect because the old bytecode was still serving. `stop-all.sh` stops the services by port and leaves the containers unless given `--all`. Both are Git Bash scripts using `netstat` and `taskkill`, so they are Windows-specific and become redundant when Phase 16 containerises the services. TASK-016's tools are DBeaver for PostgreSQL and Postman for the APIs, as the task already specified. Phase 1 (TASK-012–018) was completed out of order and never marked; only TASK-016 was genuinely outstanding. | TASK-016, TASK-034 |
| 2026-09-29 | v4.1 | NOTE on TASK-012–TASK-018: Phase 1 was completed out of order and never recorded — the toolchain was in use from the first commit while the task list still read Not started. Verified 2026-09-29 and marked Done: JDK 17.0.12 with `JAVA_HOME` set, IntelliJ in daily use, Docker 29.6.2, Node 24.19.0 with npm 11.17.0, Git 2.46.0 with `user.name`, `user.email` and `core.autocrlf=true`, and the Maven wrapper on Maven 3.9.16. Four of the seven carry a retrospective note because they were installed before Phase 2; TASK-016 and TASK-015's Angular CLI half were genuinely done on the date recorded. TASK-016's tools are DBeaver for PostgreSQL and Postman for the APIs, as the task specified; MongoDB Compass and RedisInsight remain uninstalled and are not needed until Phase 11 and Phase 8. Angular CLI 22.2.0 was installed to close TASK-015, which TASK-018's checklist depends on. | TASK-012, TASK-013, TASK-014, TASK-015, TASK-016, TASK-017, TASK-018 |
| 2026-09-29 | v4.2 | CLARIFICATION to TASK-051 and TASK-056: TASK-051's expected result was already satisfied — Q-004 was resolved by TASK-005 and recorded in `architecture.md`, and propagated to the ownership map, the Q-004 consequence section, the `address-service` schema and the ERD in `database-design.md`, plus a commented module in the parent pom. TASK-051's own description recommends the opposite, keeping the hierarchy inside `customer-service`; that text predates TASK-005 and is superseded. The decision was re-examined at the start of Phase 5 with no code written for either service, so reversal was still free, and it stands unchanged. `architecture.md` v1.3 adds the citation and a reversal trigger the original record lacked: reaching the end of Phase 9 with `customer-service` still the only consumer. Consequently **TASK-056 cannot implement "foreign keys into the hierarchy" as its description states** — `customer_addresses` and the hierarchy live in different databases, so `ward_code` is a plain column with no FK constraint, and the ward-belongs-to-district-province-country check TASK-056 requires is a REST call to `address-service` on write, exactly as `database-design.md` line 87 already specifies. | TASK-051, TASK-056, TASK-005, TASK-006 |
| 2026-09-29 | v4.3 | NOTE on TASK-052: `address-service` runs on port 8093 and connects as `address_user` to `ministore_address`. Neither the database nor the role needed creating — `infra/postgres/init/01-create-databases.sh` provisioned all nine in TASK-026, including six for services that do not exist yet, so only `ADDRESS_DB_URL`, `ADDRESS_DB_USER` and `ADDRESS_PORT` were added to `.env`. The four hierarchy tables use **natural primary keys**, not the UUIDv7 every other table in the project uses: `countries.code` is `CHAR(2)` ISO 3166-1 and the rest are the official `INT` administrative codes. The code is the identity — issued by government, stable, present in the published dataset, and the value `customer_addresses.ward_code` stores as its cross-service reference — so a surrogate key would mean carrying a second identity for nothing and losing the ability to load the dataset as published. Entities will therefore use assigned identifiers rather than `@UuidGenerator`, a different JPA shape from every service so far. Foreign keys default to `NO ACTION`, verified: a province referencing an absent country is refused. | TASK-052, TASK-026, TASK-006 |
| 2026-09-29 | v4.4 | UPDATE to TASK-052, TASK-054, TASK-056 and TASK-129: Vietnam's 2025 administrative reform moved local government to two tiers — province → ward/commune — abolishing the district level. The four-level hierarchy V1 created no longer matches the country, so a customer's real address could not be expressed. `V2__two_tier_hierarchy.sql` drops `districts` and repoints `wards` at `provinces`; both tables were empty, so it reshapes rather than migrates. The `wards` table keeps its name because `type` distinguishes ward, commune and township, and `customer_addresses.ward_code` already refers to it. Consequently **TASK-054 lists wards by province, not districts by province and wards by district**, and **TASK-056 validates that the ward belongs to the stated province and country, with no district level to check**. TASK-129's checkout form is a two-level cascade. `database-design.md` loses the `districts` table, its ERD edge, `customer_addresses.district_code` and `district_name`, and `orders.shipping_district_name`; `caching.md` collapses two key schemes into `address:wards:{provinceCode}`. The reform was surfaced when TASK-053 asked which dataset vintage to load: seeding current data into the old shape would have failed, and seeding pre-reform data would have offered customers administrative units that no longer exist. | TASK-052, TASK-053, TASK-054, TASK-056, TASK-129, TASK-006, TASK-009 |
| 2026-09-29 | v4.5 | CLARIFICATION to TASK-054: the endpoints are `GET /api/v1/addresses/countries`, `/countries/{countryCode}/provinces` and `/provinces/{provinceCode}/wards` — two levels, not the three the description assumes, per v4.4. **No pagination.** The description asks for it "where the result set is large", but the largest response is one province's wards, a few hundred rows, and a cascading dropdown needs every option to render its select — paging it would break the use case the expected result names. Reversal trigger: `countries` growing beyond the single row this storefront needs, or a province exceeding roughly a thousand wards. The lookups are **public**: published government reference data with nothing sensitive in it, needed by a guest shopper at checkout before any login exists, which `cart-service` supports explicitly. An unknown parent returns 404 rather than an empty list, so a bad code is distinguishable from a childless parent. Entities use assigned identifiers with no `@UuidGenerator` — the first in the project — and map no timestamps, since nothing in Java writes these rows. **TASK-054's expected result cannot be fully demonstrated until TASK-053 seeds the data**: the endpoints are proven to query correctly, returning `200 []` for an empty table and `404` for an absent parent, but "can drive a cascading dropdown" needs rows. | TASK-054, TASK-053, TASK-052 |
| 2026-09-29 | v4.6 | CLARIFICATION to TASK-055: the hierarchy lookups cache to `redis-cache` (6379, `allkeys-lru`, no persistence) — not `redis-state`, whose `noeviction` policy exists so carts are never dropped and must not be shared with disposable data. Keys are `address:provinces:{countryCode}` and `address:wards:{provinceCode}` with a 30-day TTL, exactly as `caching.md` specifies; `computePrefixWith(name -> name + ":")` is required because Spring's default prefix is `name::`, which would produce `address:wards::1` and silently defeat a manual `DEL`. Countries are not cached: `caching.md` lists no key for them and this storefront has one row. Values serialize with `GenericJacksonJsonRedisSerializer`, **not** `GenericJackson2JsonRedisSerializer` — Boot 4 ships Jackson 3 (`tools.jackson`) and the "2" variant binds to `com.fasterxml.jackson`, failing at the first write. Verified: a 404 writes no key, because the exception is thrown rather than returned; a successful lookup writes one key with a 30-day TTL holding JSON. **An empty list is cached like any other value**, so calling a lookup before TASK-053 seeds the data stores `[]` for thirty days and seeding will not change what callers see until the keys are deleted — the manual invalidation path is now documented in `caching.md`. Latency was not meaningfully measured: with the hierarchy unseeded both paths return an empty list and are dominated by HTTP overhead on localhost, so the figure is deferred to TASK-057, which runs after real data exists and can compare a cold and warm ward lookup against a province holding a few hundred rows. | TASK-055, TASK-053, TASK-057, TASK-009, TASK-028 |
| 2026-09-29 | v4.7 | CLARIFICATION to TASK-056 and TASK-079: TASK-056 implements `customer_addresses`, which `database-design.md` assigns to `customer-service` — a service with no module, pom or source, created by **TASK-079** in Phase 8. Phase 5 as written reaches into a service a later phase builds. TASK-056 is therefore deferred to Phase 8, to be done after TASK-079 and TASK-080 so the address book is added to a service that already owns `customers` and can enforce the account reference. Creating `customer-service` early inside Phase 5 was rejected: its other responsibilities — the `customers` table, the profile APIs, the outbox, and consuming `CustomerRegistered` — all belong to Phase 8, so an early skeleton would be a half-service revisited immediately. TASK-079's own description already anticipates this, saying the service owns "profile data, addresses, and the address hierarchy if TASK-051 placed it here"; TASK-051 placed the hierarchy in `address-service`, so TASK-079 owns addresses but not the hierarchy. Phase 5 therefore closes at six tasks once TASK-053 and TASK-057 complete, not seven. | TASK-056, TASK-079, TASK-051, TASK-006 |
| 2026-09-29 | v4.8 | CLARIFICATION to TASK-059 and the Open Questions section: TASK-059's expected result was already satisfied — Q-005 was resolved on 2026-09-19 (v1.1) and `database-design.md` carries both the decision and its reasoning at lines 62-64, with the GIN index on `product_variants.attributes` at line 594 making it concrete. The hybrid TASK-059 names as "a legitimate third option" is precisely what was chosen: a relational core with JSONB for variant attributes, giving schemaless attributes and joins in one engine and one transaction model. Separately, **Q-001 through Q-006 were still written as open and still claimed to block tasks that have since completed**, ten days after the last of them was resolved. Q-004's recommendation was actively misleading, advising the hierarchy stay in `customer-service` when the decision went to a dedicated `address-service`. Each now carries a Resolved line naming the date, the Change Log version, and where the decision lives. Q-007 (PayPal sandbox) and Q-008 (datastores in-cluster) remain genuinely open. | TASK-059, TASK-005, Q-001, Q-002, Q-003, Q-004, Q-005, Q-006 |
| 2026-09-29 | v4.9 | NOTE on TASK-060: `categories` uses a self-referencing `parent_id` with **no `ON DELETE` clause**, so it defaults to `NO ACTION` and deleting a category with children is refused. This is deliberately unlike `product_variants.product_id`, which is `ON DELETE CASCADE`: a product's variants are parts of it, whereas a subtree is a structure someone must decide the fate of. Verified — deleting a parent fails with "still referenced from table categories" and the tree is left intact. `slug` is globally UNIQUE rather than unique per parent, because it is a URL segment and `/category/fruit` must resolve to one category wherever it sits. A `CHECK (parent_id IS NULL OR parent_id <> id)` catches self-parenting, which is free and catches a real fat-finger, but it **cannot catch a longer cycle** such as A → B → A — that needs a recursive walk and remains TASK-063's job, as its description already requires. Verified with a three-level tree: a recursive CTE returns depth 1-3 with the full path, and a single-level lookup by `parent_id` returns children in `display_order`. | TASK-060, TASK-063, TASK-006 |
| 2026-09-30 | v5.0 | CLARIFICATION to TASK-061: the task description predates three revisions of `docs/database-design.md` (TASK-006, then TASK-003 at v1.3 and TASK-196 at v1.5) and contradicts it in four places. The doc wins. It asks for `products (unique sku, ... base price, ...)` but the doc puts both on the variant and says explicitly "No price column"; it says `product_variants` "where needed" but the doc requires every product to have at least one, so cart, order and inventory never branch on whether variants exist; it names `sort order` where the column is `display_order`, and omits `product_images.variant_id` and `alt_text`; and its "indexes on sku, slug, status" resolve to sku on `product_variants`, slug as a UNIQUE on `products` which builds its own index, and status on `products`. The doc also requires seven columns the description never mentions: `search_vector`, `average_rating` and `review_count` (TASK-003), `currency` (TASK-196), `compare_at_price`, `attributes` and `is_default`. Four constraints were added beyond the doc: `CHECK (status IN ('DRAFT','ACTIVE','ARCHIVED'))` because the doc names exactly three values and without it a typo becomes permanent data, `DEFAULT 'DRAFT'` on status because TASK-064's publish/unpublish implies it, `CHECK (price >= 0)`, and `CHECK (compare_at_price IS NULL OR compare_at_price >= price)` because a struck-through price below the selling price renders as a nonsense discount. **`search_vector` uses `to_tsvector('simple', ...)`, not `'english'`** — a generated column requires an IMMUTABLE expression, and `to_tsvector(text)` is only STABLE because it reads `default_text_search_config`, so the config must be named explicitly; `'simple'` rather than `'english'` because PostgreSQL 17 ships no Vietnamese dictionary and English stemming would silently drop `an`, `a`, `it`, `so` and `do`, which are English stopwords and common Vietnamese syllables. Reversal trigger: an English-language catalogue, or TASK-066 finding stemming matters more than token fidelity — changing it requires DROP COLUMN plus ADD COLUMN in a new migration. **Both "exactly one flag per product" rules are partial UNIQUE indexes, not table constraints** — a UNIQUE constraint takes no WHERE clause, so `CREATE UNIQUE INDEX ... WHERE is_default` and `... WHERE is_primary` are the only way to express them; a plain `UNIQUE (product_id)` would reject the second variant outright. `units` is seeded by `V3__seed_units.sql` with the four codes the doc names, following the `V2__seed_roles_and_permissions.sql` convention, because `products.unit_code` is NOT NULL with an FK and nothing can be inserted without it. Verified end to end: a product with two variants and three images persists and joins correctly, `search_vector` populates itself with no application code and matches on `carrot`, `carrots` and `organic carrots`, `attributes @> '{"weight":"1kg"}'` is served by a Bitmap Index Scan on the GIN index, all eight refusals fire with the aggregate left intact, one `DELETE FROM products` cascades both variants and all three images away, and deleting a `units` row in use is refused. Known search-quality gaps for TASK-066, not schema defects: `'simple'` tokenizes "Da Lat" as `da` and `lat` so a search for `dalat` finds nothing, and stopwords like `in` are indexed. | TASK-061, TASK-006, TASK-003, TASK-196, TASK-066, TASK-064 |
| 2026-09-30 | v5.1 | NOTE on TASK-062: `product_categories` is the project's **first documented exception to the standard-columns convention** — it carries `created_at` but no `updated_at`, because a join row is inserted or deleted and never modified. TASK-062 asks for "indexes in both directions", which is one index, not two: the composite primary key `(product_id, category_id)` already answers "categories of this product" through its leading column, so only the reverse direction needs `INDEX (category_id)`; an explicit `INDEX (product_id)` would duplicate the PK index and cost writes for nothing. The two foreign keys are deliberately opposite — `product_id` CASCADE because an assignment is part of the product, `category_id` RESTRICT because a category is a structure someone must empty first. **A prediction made while planning this task was tested and proved false, and is recorded here so it is not repeated:** it was claimed that RESTRICT would refuse a single statement that clears the assignments and deletes the category together via a data-modifying CTE, forcing TASK-063 to unassign as a visible step. It does not — the statement succeeded. RESTRICT and NO ACTION are both AFTER-ROW triggers differing only in that NO ACTION may be deferred, and every foreign key in this schema is non-deferrable (`condeferrable = false` on all seven), so the two are behaviourally identical here. RESTRICT documents intent rather than adding a guarantee. Verified: a product belongs to several categories and a category holds several products, both directions list correctly, the shop-page query is served by a Bitmap Index Scan on `idx_product_categories_category`, a duplicate assignment is refused by the composite PK, deleting a category with products is refused, and deleting a product cascades its assignments away while leaving the categories standing — including one left deliberately empty. | TASK-062, TASK-061, TASK-063, TASK-006 |
| 2026-09-30 | v5.2 | NOTE on TASK-063, with a DECISION affecting Phase 6 onward: **API paths follow `coding-conventions.md`, not the existing code.** That document specifies `/api/v1/shop` for storefront and `/api/v1/admin` for dashboard, and `local-development.md` and `service-communication.md` both use `/api/v1/shop/products`; but every controller built so far uses `/api/v1/internal/**` or a bare resource path. Catalog adopts the documented convention — `/api/v1/admin/categories` here, `/api/v1/shop/**` from TASK-065 — leaving `internal-identity-service`'s four controllers inconsistent until a later task realigns them. The gateway's `securityMatcher` gains `/api/v1/admin/**` alongside `/api/v1/internal/**`, without which admin paths fall into the `permitAll` chain and lose gateway-level token verification; its new route is scoped to `/api/v1/admin/categories/**` rather than `/api/v1/admin/**` so `order-service` and `inventory-service` can claim their own admin paths later. `JwtDecoderConfig` is the **third** copy of the internal-token decoder. Extraction to `common` was considered and rejected for now: `common` is on `customer-auth-service`'s classpath, which issues customer tokens and must not gain an internal-token decoder bean, so making it conditional is design work deserving its own task — revisit when `order-service` becomes the fourth. `Category.parent_id` is a plain UUID column, **not a `@ManyToOne`**: nothing navigates to the parent object, the tree listing assembles every node from one query in memory, and an association would add a lazy proxy plus a second copy of the value that goes stale within a transaction after a move. Cycle prevention is a recursive CTE climbing from the proposed parent to the root — one query at any depth, where walking parents in Java is an N+1 that also never terminates on already-cyclic data. `BadRequestException` was added to `common` (400), which had `ConflictException` and `ResourceNotFoundException` but no 400 sibling. **`start-all.sh` and `stop-all.sh` still listed only three services** and were never updated when `address-service` and `catalog-service` were created, so neither started or stopped; both now cover 8090-8094. Verified end to end through the gateway: create returns 201 with a UUIDv7 and `active` defaulting to true, the tree nests three levels with siblings in `display_order`, a legitimate move succeeds, and both cycle forms return 400 `CATEGORY_CYCLE` — including `A -> B -> A`, which the CHECK constraint cannot express and the database would have accepted. Duplicate slug 409, invalid slug 400 naming all bad fields at once, unknown parent 404, delete-with-children 409, delete-leaf 204, malformed JSON 400. **Two paths remain unproven:** `@PreAuthorize` is shown to allow but never to refuse, because the bootstrap admin holds all eight catalog permissions and a 403 needs a second account with a narrower role; and `CATEGORY_IN_USE` cannot fire until products exist, so TASK-064 is its first real exercise. | TASK-063, TASK-046, TASK-062, TASK-064, TASK-065, TASK-047 |
| 2026-10-01 | v5.3 | NOTE, not tied to a numbered task: the customer password minimum is now configurable and set to **3** for local testing. `INTERNAL_PASSWORD_MIN_LENGTH` had been lowered to 3 some time earlier, but `customer-auth-service` hard-coded `@Size(min = 12, max = 128)` on `RegisterCustomerRequest.password`, so storefront registration kept refusing short passwords while the dashboard accepted them — a half-applied change that would have surfaced as a confusing 400 during Phase 8. A bean-validation annotation attribute must be a compile-time constant, so a configurable minimum cannot live in `@Size`; the minimum moved into `CustomerRegistrationService`, mirroring what `internal-identity-service` already does with `PasswordTooShortException` and `AuthProperties.passwordMinLength`. The maximum stayed on the annotation — 128 is a bcrypt-era guard, not a policy, and never changes. **Consequence for clients:** too-short now returns `400 PASSWORD_TOO_SHORT` with no `fieldErrors` entry, where it previously returned `400 VALIDATION_FAILED` naming the `password` field; the Angular registration form must branch on the code rather than read the field. `@NotBlank` still runs first, so an empty password is a field error and never reaches the service check. A **separate** env var, `CUSTOMER_PASSWORD_MIN_LENGTH`, was added rather than reusing the internal one: the two account domains set their own policies, and a storefront permitting weak passwords must never be the reason an employee account is weak. `.env.example` carries 12, not 3, so the committed template ships a real policy. The yml default is `${CUSTOMER_PASSWORD_MIN_LENGTH:12}` — a missing variable falls back to a policy rather than to 0, which would accept an empty password. Verified: a 2-character password returns `PASSWORD_TOO_SHORT` naming 3; a 3-character password registers (201), stores as bcrypt `$2a$12$` with the plaintext absent from the row, logs in successfully, refuses a wrong password with 401, and writes its `CustomerRegistered` outbox event in the same transaction; the internal domain's minimum is unaffected. | TASK-039, TASK-043, TASK-079 |
| 2026-10-01 | v5.4 | DECISION and NOTE on TASK-064. **Images are stored on a local volume**, not object storage: `product_images.url` holds a path relative to the media root (`/media/products/{uuid}.jpg`), never an absolute URL, so the host can change without a data migration. MinIO was rejected for now because it adds a stateful service while **Q-008 — whether datastores run in-cluster — is explicitly still open and blocks Phase 17**, and because a catalogue of a few hundred products does not need it; the project's existing pattern is the simpler option with a written reversal trigger, as with PostgreSQL full-text over Elasticsearch. **Reversal trigger: catalog-service running more than one replica**, which needs a ReadWriteMany volume many storage classes do not offer. Serving is temporarily done by catalog-service via a `WebMvcConfigurer`; TASK-178 moves it to NGINX, and nothing stored changes because the url is relative. **`DELETE /api/v1/admin/products/{id}` archives rather than deletes**, deviating from the task description's "delete": `ARCHIVED` already exists in `ck_products_status` and nothing else in the system would ever set it, and `order_items.variant_id` and `inventories.variant_id` hold variant ids with no foreign key, so a hard delete leaves them dangling — orders still display correctly because they snapshot sku, name and price, but `order_items.variant_id` is documented as a reference for analytics and those joins would silently return nothing. Variants get **their own sub-resource endpoints** rather than being nested in the product PUT, because a nested full replace needs diff logic whose "remove the absent" branch is the same dangling-reference hazard. **There is no variant delete** and **currency is immutable after creation** — changing it means changing every sibling at once. `products.search_vector` is deliberately **not mapped**: it is `GENERATED ALWAYS AS ... STORED`, and PostgreSQL rejects any write supplying a value, so mapping it would break every INSERT. Entity parent/foreign-key columns are plain UUIDs rather than `@ManyToOne`, consistent with v5.2's reasoning for `Category.parent_id`. **Two defects found and fixed during verification:** `averageRating` returned null from create because `average_rating` is mapped `insertable=false, updatable=false` so Hibernate never reads it back — fixed by initialising the field to `BigDecimal.ZERO`, mirroring the database default; and deleting the primary image left the product with **zero** primaries, which `uq_product_images_one_primary` permits because it only forbids two — fixed by promoting the next image by display order after the delete flushes. **Upload security**, both attacks tested rather than assumed: the client filename is never used (a UUID is generated), and the content type is determined by **sniffing magic bytes**, not the client-supplied `Content-Type` header, because these files are served back from our own origin and an HTML file accepted as `image/png` would be stored XSS — an HTML payload labelled `image/png` returns 400 `UNSUPPORTED_IMAGE_TYPE`, and a multipart filename of `../../../../pwned.png` was accepted as a valid PNG and stored under a UUID with no file created anywhere outside the media root. **Tooling note:** in Git Bash, `curl -F "file=@/abs/path;type=image/png"` fails with error 26 — MSYS2 rewrites Unix-looking arguments into Windows paths and treats `;` as a path-list separator, mangling the argument before curl sees it. Use a relative path, or omit `;type=` and let curl infer from the extension. Separately, the `.trim()` calls guarding `currency` are defensive only: `CHAR(3)` pads values *shorter* than three characters, and ISO 4217 codes are always three, so no padding occurs. **Known and deliberate:** `GET /api/v1/admin/products` returns ARCHIVED products, correct for an admin view that must be able to restore one — **TASK-065 must filter the storefront to ACTIVE**. `start-all.sh` and `stop-all.sh` were already corrected in v5.2. | TASK-064, TASK-061, TASK-063, TASK-065, TASK-178, TASK-196, Q-008 |
| 2026-10-01 | v5.5 | NOTE on TASK-065, with a CLARIFICATION covering an omission in TASK-062 and TASK-064. **`product_categories` was read by two queries and written by nothing**: TASK-062 created the join table, TASK-064 built the product APIs without an assignment endpoint, and nothing since filled the gap — so the detail page's category list was permanently empty and TASK-065's category filter, its headline feature, could never match a row. `PUT /api/v1/admin/products/{id}/categories` was added here with full-replace semantics mirroring `RoleService.setPermissions`: every id is validated before anything is written, so a partially-applied assignment is impossible, and the set is deduplicated because sending an id twice would violate the composite primary key. Folded into TASK-065 rather than reopening two tasks marked Done. **Storefront endpoints live under `/api/v1/shop` and are public** — no `@PreAuthorize` anywhere in `ShopController`, because a guest browses before any account exists, which `cart-service` depends on. `ShopProductResponse` deliberately omits `status`: an unpublished product returns **404, not 403**, because 403 confirms it exists. Lookup is by slug and status in a single query so there is no window where a draft is fetched and then filtered. The **category filter rolls up to descendants** via a recursive CTE — clicking "Fresh Food" shows products in "Vegetables", since a tree that does not roll up is useless for browsing — and only active categories are walked. The **price filter applies to the default variant**, not "any variant in range", because the default variant's price is what the card displays and filtering on any other basis would return products whose shown price sits outside the requested range. `categoryIds` reaches the native query as a PostgreSQL array literal rather than an `IN` list, because Spring Data cannot expand an empty collection and the unfiltered case needs one; a boolean short-circuits the clause entirely. Sorting uses `CASE` expressions over a bound parameter rather than string concatenation, so the sort value can never be SQL. Pagination returns a custom `PageResponse`, not Spring's `Page`, whose JSON is not a stable contract. Page size is clamped to 48. **Verified:** rollup returns 4 from the root and 2 from each child; a DRAFT product is absent from every listing and 404 on detail while the admin API still serves it; an inactive category is hidden from the storefront tree but present in the admin tree; all four sorts order correctly; price and currency filters match the default variant; `size=2` pages correctly with right `first`/`last` and a past-the-end page returning empty with correct totals; `size=100` clamps to 48; unknown sort and inverted price range both return 400. **The listing is three statements, not an N+1** — `EXPLAIN ANALYZE` shows the main query's nested loop re-executing the variant index scan with `loops=4`, which accounts for 4 of 5 recorded scans, and `product_images` recorded exactly +1 because its batch lookup is a plain `IN` that a nested loop cannot inflate. Statement counting via `pg_stat_statements` was not possible: it is available but not installed, and installing it needs `shared_preload_libraries` and a restart. | TASK-065, TASK-062, TASK-064, TASK-067, TASK-196 |
| 2026-10-01 | v5.6 | NOTE on TASK-066. The **decision half of the expected result was already satisfied**: Q-001 resolved on 2026-09-22 (v1.3) and `architecture.md` records `search-service` as Deferred with its reversal trigger — "relevance tuning, typo tolerance, or faceted filtering becoming real requirements, or the catalogue passing roughly 100k products". TASK-066 is therefore implementation plus this note, not a fresh choice. Search is a `q` parameter on the existing `/api/v1/shop/products` listing rather than a separate endpoint, so it composes with the category, price and currency filters and reuses pagination; `caching.md`'s listing key has no `q`, so TASK-067 must decide whether search results are cached at all. **`unaccent` was added in V5** because the storefront is Vietnamese and shoppers routinely type without tone marks: without it `ca rot` does not match `Cà rốt`, which is most real traffic, not an edge case. Both `unaccent` overloads are **STABLE, not IMMUTABLE** — an earlier claim here that the two-argument form is immutable was wrong — so `immutable_unaccent` **asserts** immutability rather than inheriting it. That is the standard workaround, with one consequence: if `unaccent.rules` is ever edited, every stored `search_vector` is stale and the column must be regenerated. A generated column's expression cannot be altered in place, so V5 drops and recreates `search_vector` and its GIN index; existing rows recompute automatically. `catalog_user` owns the database and `unaccent` is installable without superuser, verified by a dry run before the migration was written. The query uses **`websearch_to_tsquery`, not `to_tsquery`**: the latter raises a syntax error on a stray operator, turning a shopper's typo into a 500, while the former accepts arbitrary text and supports quoted phrases, `or` and `-exclusion`. Both sides run through `immutable_unaccent`; unaccenting only one would mean they never match. `'simple'` is unchanged from TASK-061 — unaccent handles diacritics, not stemming. `sort=relevance` is the default when `q` is present and rejected with 400 when it is not, which is why `sort` lost its controller-level default: `defaultValue="name"` cannot distinguish an omitted sort from an explicit one. **Verified:** every accented and unaccented spelling of four Vietnamese products resolves; AND, phrase, OR and exclusion syntax all work; four malformed queries return 200 rather than 500; relevance ordering differs from alphabetical and matches raw `ts_rank` scores; search composes with category, price and currency. **Known gaps, all pre-existing and covered by the documented reversal trigger:** `dalat` finds nothing because `Đà Lạt` is two tokens, `rau muongs` finds nothing because `'simple'` does not stem, and English terms find nothing because the catalogue has no English text. **Tooling note:** Git Bash replaced every Vietnamese character with a literal `?` before the request left the shell, storing `C?i xanh` as 8 bytes — the database is UTF8/UTF8 and was not at fault. Non-ASCII test input must go through Python or a file, with `PYTHONIOENCODING=utf-8`, because Windows Python defaults stdout to cp1252 and raises on `ố`. | TASK-066, TASK-061, TASK-065, TASK-067, Q-001 |
| 2026-10-01 | v5.7 | NOTE on TASK-067, with a DEFECT found in shipped code. **The listing is not cached.** TASK-067 names "product detail and the category tree" and `caching.md`'s listing key — `catalog:listing:{categorySlug}:{currency}:{page}:{sort}` — predates TASK-065's price filters and TASK-066's `q`, so caching on it would serve an unfiltered page to a shopper who asked for `minPrice=20000`. That row in `caching.md` must not be used as written; TASK-068 or a later task should correct it or drop it. **Invalidation is direct, not event-driven**, contrary to the task description: TASK-068 publishes the events and comes *after* this task, and `caching.md` already prescribes direct eviction for the tree ("not an event"). TASK-068 may add the event path as a second trigger. **DEFECT, found by verification and fixed here:** `GenericJacksonJsonRedisSerializer.builder().build()` writes plain JSON with **no type marker**, so reads returned a `LinkedHashMap` and every cache hit threw `ClassCastException` as a 500 — writes succeeded, which is why it looked healthy. `address-service` uses the identical serializer for a generic `List` return type and **may have the same latent fault**; it could not be tested because `countries` is empty until TASK-053 seeds it, so this is a suspicion, not a finding. The fix uses **typed `JacksonJsonRedisSerializer` per cache** rather than `enableDefaultTyping`: a generic serializer must write a class name into the payload and instantiate it on read, which is the Jackson gadget-deserialization surface, whereas a typed serializer stores plain JSON and the class is fixed in code — nothing in Redis can choose what gets constructed. The cost is that a new cache must be declared in `CacheConfig`; there is deliberately no default configuration to fall back on. `List<CategoryTreeNode>` needs a `JavaType`, built with `TypeFactory.createDefaultInstance()` — Jackson 3 renamed `defaultInstance()`. `RedisCacheManagerBuilderCustomizer` now lives in `org.springframework.boot.cache.autoconfigure`, not `org.springframework.boot.autoconfigure.cache`: the fourth time Boot 4's per-technology autoconfiguration split has moved a class this project depends on. Eviction is deferred to **`afterCommit`**: evicting inside the transaction leaves a window where a concurrent reader sees the old committed row and re-caches it for the full TTL. That path is exercised by every eviction but **the race it prevents was not reproduced** — it needs concurrent load. **A second defect, found while auditing:** `addVariant` lost its `@Transactional` when a method body was replaced, which would have let `clearCurrentDefault` commit separately from the variant insert and leave a product with zero default variants if the insert failed. Restored. **Known staleness window, accepted:** renaming a category leaves cached product details showing the old category name, because `ShopProductResponse` embeds it; closing that needs a `SCAN` over `catalog:product:*` on a shared LRU instance to correct a name that changes approximately never, so the 1-hour TTL bounds it instead — which is what `caching.md` means by "events give correctness; TTLs give resilience". **Verified:** keys are exactly `catalog:product:{slug}` and `catalog:category:tree` with no doubled colon, TTLs 3600 and 21600; a warm request costs zero database scans; cold and warm responses are byte-identical including Vietnamese text; an edit is served fresh immediately; an untouched product stays cached, so eviction is targeted rather than a flush; renaming a slug removes the old key and the old slug 404s; a category write evicts the tree; unpublishing evicts and the storefront 404s. | TASK-067, TASK-055, TASK-065, TASK-066, TASK-068, TASK-009 |
| 2026-10-09 | v5.8 | NOTE on TASK-068, with two CLARIFICATIONS and a defect in a Phase 0 document. **TASK-068 names four event types; `kafka-events.md` defines two, deliberately.** `ProductDeleted` is `ProductUpdated` with `changedFields: ["status"]` and `status: ARCHIVED` — which is what TASK-064's archive-instead-of-delete produces, and exactly what the document's own example shows — and the price-change event is `ProductUpdated` with `changedFields: ["variants"]`, also shown in the document. The catalog is authoritative; no new event types were invented. **`setCategories` and all three image methods emit nothing**: the documented payload has no categories or images field and `inventory-service` is the only consumer, so emitting them would invent a contract. **DEFECT in `database-design.md`:** its shared `outbox_events` definition has **no `correlation_id` column**, but `kafka-events.md`'s envelope requires `correlationId` and explains why — one id across every event caused by one user action. The relay publishes from a scheduler thread where the request-scoped value is long gone, so it must be captured at write time; V7 adds the column and `OutboxEvent`'s constructor fills it from `CorrelationId.current()`. **`customer-auth-service` has the identical gap** and will need the same addition before its `CustomerRegistered` events can be traced. Verified end to end: an `X-Correlation-Id` header reached both the outbox row and the Kafka envelope, shared across two events from one action. **Boot 4's per-technology autoconfiguration split bit for the fifth time:** raw `spring-kafka` puts the library on the classpath but not `KafkaAutoConfiguration`, so `KafkaTemplate` had no bean and the application failed to start. The correct artifact is `spring-boot-starter-kafka`, matching `spring-boot-starter-flyway` (v2.1), `-data-redis`, and `-cache` (v5.7). **The broker runs with `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`** and no task provisioned topics — `kafka-events.md` left that "to Phase 3", which passed without it. `product-events` is now declared as a `NewTopic` bean, which also pins the 3 partitions the catalog specifies; an auto-created topic would have had one partition and silently lost the per-product ordering the `productId` key exists to provide. **`kafka-ui` sits behind compose profile `tools`**, which `start-all.sh` does not activate, so it had been down for twelve days; it runs on 8081, not 8080, which v1.8 recorded as permanently taken by Jenkins. **A second empty-file incident:** `V7__outbox_correlation_id.sql` was created at 0 bytes, Flyway applied it "successfully" with checksum 0, and the column was never created — exactly the failure mode flagged at TASK-060. Recovery required deleting the `flyway_schema_history` row before the real content could run, since filling the file changes its checksum. The pre-flight check now covers `.sql` as well as `.java`, which is why this one was missed. Relay design: sends are **synchronous**, because an async send could mark a row published before the broker acknowledged it — the one failure the outbox exists to prevent; the batch **stops at the first failure** rather than skipping, so a broker hiccup cannot reorder an aggregate's events; `acks=all` with `enable.idempotence=true` covers the producer side. Delivery is at-least-once by design, which is why every consumer in `kafka-events.md` is made idempotent by a database constraint. **Also verified:** prices serialize as quoted decimals at scale 4 — normalising with `setScale(4)` was needed because a `BigDecimal` from the request body carries scale 0 while one loaded from `NUMERIC(19,4)` carries scale 4, so the same field appeared as both `"48000"` and `"25000.0000"`; `payload` uses `@JsonRawValue` so it arrives as a nested object rather than a re-encoded string; and a row inserted directly into the outbox, which the relay had never seen, was published within a second. **Not demonstrated:** `Propagation.MANDATORY` on `ProductEventPublisher` never fires, because every caller is transactional — proving it refuses an untransacted call needs test code, which belongs to TASK-070. **Bookkeeping:** TASK-066's status was never set when it merged — commit `37b3d86` edited the wrong line, marking TASK-067 instead — and the following commit then marked TASK-068. Both corrected here. | TASK-068, TASK-008, TASK-064, TASK-066, TASK-067, TASK-070, TASK-006 |
| 2026-10-09 | v5.9 | NOTE on TASK-069, with a CLARIFICATION and a scope boundary drawn from `authentication.md`. **The justification the task asks for was already written:** `service-communication.md` records the `cart-service` → `catalog-service` edge and its reasoning — called on every cart render, the cart stores only `variant_id` and quantity so price must be fetched live, and the latency is visible to the customer. TASK-004 made the decision; TASK-069 is implementation. **CLARIFICATION:** the task says the endpoint is "used by cart and order", but `service-communication.md` lists only two gRPC edges and only one reaches catalog — `order-service`'s gRPC edge goes to `inventory-service` and belongs to TASK-073. The contract still serves order-service's needs indirectly: `VariantDetail` carries `sku`, `product_name`, `variant_name`, `unit_code` and `price`, which is precisely what `order_items` snapshots at checkout. **Spring Boot 4 ships official gRPC support** — `spring-boot-starter-grpc-server`, with `protobuf-maven-plugin` and `grpc-bom` version-managed by the BOM — so no community starter was needed. The plugin is `io.github.ascopes:protobuf-maven-plugin` 5.x, whose required parameter is `protoc` (a version string, not `protocVersion`) and whose generator plugins go under `plugins` with `kind="binary-maven"`. `sourceDirectories` is set explicitly rather than relying on the undocumented default, because a wrong default generates nothing and fails later as "cannot find symbol" on the stubs. Generated sources land in `target/generated-sources/protobuf/`, with no `java/` segment. **Design:** one batched RPC, `GetVariants`, because a cart has many lines and one call per line would multiply the round trip this edge exists to avoid — verified at two table scans for three variants across two products. Unknown and malformed ids return in `missing_variant_ids` rather than failing the call, since a cart can legitimately hold a variant whose product was archived and failing the whole call would hide the lines that are still valid. Prices are decimal **strings** at scale 4: protobuf has no decimal type and a double cannot hold money exactly, the same reasoning as the Kafka payloads. `purchasable` reports whether the product is ACTIVE, so an archived product's variant is returned and marked rather than silently omitted — the cart needs to know which line to drop. proto3 has no null, and `setVariantName(null)` throws, so nullable columns are guarded before being set. **The gRPC endpoint requires authentication**, which `spring-grpc` enforces by default and which matches `authentication.md`'s explicit rejection of network-level trust — "a single misconfigured route, a port exposed by accident, or a compromised pod inside the cluster makes every internal endpoint open". Verified: an unauthenticated call returns `UNAUTHENTICATED`. **Deliberately out of scope:** `authentication.md` resolves Q-003 by propagating the *customer's* token for user-initiated calls, but `catalog-service` has no customer-issuer decoder, and the document itself places that work in Phase 8 — "the first genuine service-to-service call is cart-service → catalog-service for pricing, in Phase 8; that is the point at which issuance should be built, with the registry designed against a caller that actually exists." TASK-069 therefore validates internal tokens only, and Phase 8 decides the final model. **Verified against a client built from the server's own reflection service**, not from the local proto, which proves the published contract is consumable by a third party: three variants resolved with Vietnamese names intact, scale preserved (`25000.5` returned as `25000.5000`), an archived variant marked `purchasable=false`, a null variant name returned as proto3's empty string, and both a malformed id and an unknown UUID reported as missing. | TASK-069, TASK-004, TASK-007, TASK-048, TASK-065, TASK-073 |
| 2026-10-09 | v6.0 | NOTE on TASK-070, closing Phase 6. `catalog-service` goes from **zero automated tests to 46**, taking the project from 34 to 80; CI previously compiled this module and ran nothing, so seven migrations, a `.proto` and roughly 3,000 lines of Java were covered only by manual verification. **Four tests exist because the defect already happened once:** `averageRatingIsZeroNotNullOnCreate` (v5.4 — `insertable=false` meant Hibernate never read the column back), `promotingANewDefaultClearsTheOldOne` (the partial unique index permits zero and forbids two), `aFailedCreateLeavesNeitherProductNorEvent` (SKU_TAKEN is thrown after `products.save`, so without a rollback the failed create orphans both a product row and an outbox event), and `thePublisherRefusesToRunOutsideATransaction`. **That last one closes an item v5.8 recorded as undemonstrated:** `Propagation.MANDATORY` could not be exercised by hand because every caller is already transactional, and it now provably throws `IllegalTransactionStateException` and writes nothing. `CATEGORY_IN_USE` also fires for the first time — manual verification always tested products and categories separately, so it had never run. **The shared-base-class trigger from `AbstractIntegrationTest` fired and was consciously declined.** That comment said "revisit when a third needs it", and catalog is the third; but the genuinely common part is the singleton Postgres container, about ten lines, while catalog's additions — a Redis container, an RSA key pair, a media directory — are most of the file. Publishing a test-jar from `common` is more build machinery than ten shared lines justify. **Revised trigger: extract when two services need the same NON-TRIVIAL setup, not when a third needs any setup.** Containers start in a static initializer and are never stopped, because `@Container` stops them per class while Spring caches the context across classes — the defect this project already hit. **Redis is a real container rather than `spring.cache.type=none`**, because the cache serialization path is exactly where TASK-067's `ClassCastException` lived and a no-op cache manager would have hidden it. Kafka uses `@EmbeddedKafka` rather than a container: an in-process KRaft broker starts in about a second where a container takes twenty, in a suite that runs on every push. `OutboxRelay` gained `@ConditionalOnProperty(..., matchIfMissing = true)` so the relay is off in tests that have no broker — production behaviour is unchanged, and it doubles as an operational kill switch. Only `OutboxRelayTest` turns it on. `@AutoConfigureMockMvc` lives in `spring-boot-webmvc-test`, not `spring-boot-starter-test`; `testcontainers-redis` is `com.redis`, not `org.testcontainers`, with its own BOM-managed version (2.2.4). The gRPC port is `0` in tests so Surefire reusing a JVM across classes cannot collide on a fixed port. **Cost, stated plainly:** catalog-service's suite takes about 1m25s, more than the other two services combined, because `ShopBrowsingTest` and `OutboxRelayTest` each need their own Spring context. Acceptable now; the number to watch as the suite grows. **Not covered:** `@PreAuthorize` is still only ever shown allowing, never refusing, because the bootstrap admin holds all eight catalog permissions and a 403 test needs a second account with a narrower role — unchanged since v5.2 and now the oldest open gap in this service. | TASK-070, TASK-058, TASK-063, TASK-064, TASK-067, TASK-068, TASK-069 |
| 2026-10-09 | v6.1 | NOTE on TASK-071, opening Phase 7. `inventory-service` is the **sixth** running service, on 8095, following the port convention after catalog's 8094 and leaving 9095 for TASK-073's gRPC stock check. No provisioning was needed: `infra/postgres/init/01-create-databases.sh` has created `ministore_inventory` owned by `inventory_user` since Phase 1, and `INVENTORY_DB_PASSWORD` was already in `.env` — only `INVENTORY_DB_URL`, `INVENTORY_DB_USER` and `INVENTORY_PORT` were added. The skeleton deliberately omits Kafka, gRPC and Redis: each arrives with the task that needs it — TASK-075 consumes `ProductCreated`, TASK-073 adds the gRPC stock check, and `caching.md` lists no inventory key at all. `spring-boot-starter-flyway` rather than bare `flyway-core`, per the v2.1 lesson where the library alone means `spring.flyway.*` is read by nobody and migrations silently never run. **Two things worth recording because they look like faults and are not.** Flyway logs `No migrations found. Are your locations set up correctly?` as a WARN and starts anyway — `classpath:db/migration` does not exist until TASK-072 — and it creates `flyway_schema_history` regardless, so the database holds one table rather than none. And **an unauthenticated request returns 403, not the 401 the other services give**: there is no JWT decoder yet, so Spring Security has no mechanism to challenge with and falls through to access-denied instead of unauthorized. It becomes 401 when TASK-073 adds the decoder with the real endpoints. Verified: health UP with the `db` component UP, the service connected to `ministore_inventory` as `inventory_user` confirmed from the server side rather than from configuration, actuator reachable while every other path is refused, and the Maven reactor now resolving seven modules. `start-all.sh`, `stop-all.sh` and `run.sh` all cover 8095. | TASK-071, TASK-072, TASK-073, TASK-075, TASK-034 |
| 2026-10-09 | v6.2 | NOTE on TASK-072, with a CLARIFICATION. **Four tables were created, not the three the task names.** `database-design.md`'s ownership map assigns `inventory-service` four — `inventories`, `inventory_transactions`, `warehouses` and `outbox_events` — and TASK-076, which publishes `InventoryReserved` and `InventoryReservationFailed`, does not mention creating the outbox either. It is created here, in the task called "Inventory schema and migrations", with `correlation_id` present from the start: catalog's outbox arrived separately in TASK-068 and then needed a V7 to add that column, which is the mistake not worth repeating. **Multi-warehouse is in scope structurally, not operationally.** `database-design.md` settles the task's "if multi-warehouse is in scope" clause: stock is keyed `(variant_id, warehouse_id)` and one `DEFAULT` warehouse is seeded, so no allocation logic is needed today and adding a second location later requires no primary-key migration. Verified by stocking the same variant in two warehouses. The seeded row is found by its UNIQUE `code`, never a hardcoded UUID. **`inventories.variant_id` and `inventory_transactions.variant_id` have no foreign key** — only two FKs exist in the schema and both point at `warehouses`. catalog-service owns variants, and inventory learns of new ones from `ProductCreated`; this is the same cross-service rule that keeps `customer_addresses` from referencing `wards`. **Both idempotency guards `kafka-events.md` names are in place and tested.** The composite primary key refuses a second stock row for the same variant and warehouse, so a replayed `ProductCreated` cannot duplicate it. `UNIQUE (reference_type, reference_id, type)` refuses a second `RESERVE` for one order while still permitting that order's `RELEASE` — the `type` column in the key is load-bearing, since a unique on `(reference_type, reference_id)` alone would have made cancellation impossible. **`reference_type` and `reference_id` are deliberately nullable**, and PostgreSQL's default `NULLS DISTINCT` is what lets any number of unreferenced `RECEIPT` and `ADJUST` rows coexist; three were inserted and all three kept. Had the columns been made NOT NULL, or the index declared `NULLS NOT DISTINCT`, a warehouse could have recorded exactly one stock receipt ever. `inventory_transactions` is append-only with no `updated_at` — the **second** documented exception to the standard-columns convention after `product_categories` — because a movement that happened cannot later have happened differently; a correction is a new `ADJUST` row. A `CHECK` on `type` was added beyond the document, which names the five values without constraining them, consistent with `ck_products_status`. **Verified:** available is `on_hand − reserved` and computed on read, 100 − 30 returning 70; `quantity_reserved <= quantity_on_hand` catches both over-reserving and shipping below existing reservations, which is why availability can be derived rather than stored; negative stock, an unknown movement type, and a duplicate stock row are each refused. | TASK-072, TASK-006, TASK-008, TASK-071, TASK-075, TASK-076 |
| 2026-10-09 | v6.3 | NOTE on TASK-073, which **closes the oldest open verification gap in the project**. Since v5.2 and restated in v6.0, `@PreAuthorize` had only ever been shown *allowing* — the bootstrap admin holds every permission, so no 403 was reachable. A temporary role holding only `category:read` and an account bearing it produced the definitive result: with one genuine `typ=access` token, `/api/v1/admin/stock` returned **403 ACCESS_DENIED** (needs `inventory:read`), `/api/v1/admin/categories` returned **200** (needs `category:read`, held), and `/api/v1/admin/products` returned **403** (needs `product:read`). The 200 in the middle is what makes it conclusive: same token, same session, allowed exactly where the permission exists. Both the role and the account were removed afterwards and the counts restored. **Two things learned while doing it.** A new internal account's first login returns `mustChangePassword: true` with a **`typ: password_change`** token carrying no roles and no perms — the first attempt used it unknowingly and got a 403 that proved nothing, since a token with no permissions is refused everywhere; completing the password change was required to get a real access token. It did incidentally confirm the converter's `typ != access → no authorities` rule holds in a second service. And **there is no DELETE endpoint for internal users**, deliberately: v3.7 ties audit records to accounts, so they are deactivated rather than removed. **TASK-071's 403-instead-of-401 is resolved**, exactly as v6.1 predicted — with a `JwtDecoder` present, the bearer-token entry point now answers 401. That decoder is the **fourth** copy of `JwtDecoderConfig` + `InternalTokenProperties`, and v5.2's trigger ("revisit when order-service becomes the fourth") has fired. **Extraction was declined for a specific reason, not inertia:** moving it to `common` makes the bean exist wherever `common` is on the classpath, which collides with the decoders `catalog-service` and `api-gateway` already define — both would get two `JwtDecoder` beans and fail to start. Extraction therefore means refactoring three services in one commit and belongs in its own task, with five more services still to come. **The low-stock filter compares `available`, not `quantity_on_hand`** — verified with a row holding 50 on hand but only 5 available against a reorder level of 8, which on-hand would have called healthy. An unknown variant returns an empty list rather than 404, because a variant with no stock row is a real answer. **The gRPC check calls the same `StockService.availableByVariant` the REST view uses**, so "both interfaces return consistent availability" holds by construction rather than by two implementations agreeing: database, REST and gRPC all returned 70 and 5 for the same variants. Verified against a client built from the server's own reflection service rather than the local proto: requesting more than available yields `sufficient=false` per line with `allAvailable=false` overall, a mixed order reports which line failed rather than a bare rejection, an unknown variant is `available=0` rather than an error, a malformed id fails only its own line, and an unauthenticated call returns `UNAUTHENTICATED`. **Tooling note:** the `.proto` was first created under `src/main/java/proto/`, where IntelliJ treats it as a Java package; the plugin failed loudly with `NO SOURCES`, which is better than the silent no-op an empty `.sql` migration gives. Protos belong in their own source root at `src/main/proto`. | TASK-073, TASK-069, TASK-071, TASK-072, TASK-004, TASK-063 |
| 2026-10-11 | v6.4 | NOTE on TASK-074, with a **defect found and fixed under concurrency that no sequential test would have caught**, and a correction to an earlier claim. **The task's three operations were undefined and are now fixed:** reserve holds stock (`reserved += q`, on_hand untouched), **confirm means shipped** (`on_hand -= q` and `reserved -= q`, so availability is unchanged by it), release returns the hold without moving stock. **`inventory_transactions.quantity` was under-specified** — `database-design.md` gives only "+50 receipt, -2 shipment", covering the two types that move on_hand and saying nothing about RESERVE or RELEASE, which move `quantity_reserved`. Adopted: **signed by effect on sellable stock**, so RESERVE is negative and RELEASE positive. A consequence worth stating: `SUM(quantity)` is not one meaningful total across all types, because the ledger records two different quantities. **Retry cannot live inside the transaction it retries** — once a version check fails the transaction is rollback-only — so the retry loop is a separate non-transactional bean calling a `REQUIRES_NEW` executor. A self-call would bypass the proxy and silently run without a new transaction. **DEFECT 1, found by racing 20 threads for 10 units:** no oversell occurred, but **seven callers received 500s**, having exhausted five retries. Optimistic locking is the wrong tool for a single hot row: `@Version` suits rare conflicts, and twenty threads on one row lose repeatedly. Replaced the read with a `PESSIMISTIC_WRITE` lock so contenders queue instead of colliding; `@Version` stays and still protects any path not taking the lock. **DEFECT 2, and a correction to v6.4's own first attempt:** it was claimed in Stage 2 that flushing would let `catch (DataIntegrityViolationException)` handle a concurrent duplicate cleanly. **That was wrong.** The flush does surface the exception inside the try, but a constraint violation marks the transaction rollback-only, so returning normally still throws `UnexpectedRollbackException` at commit — nine of them, exactly matching nine 500s in the replay race. Fixed by **locking before the idempotency check rather than after**: contenders acquire the row only once the previous caller has committed, so the check is authoritative and the constraint is never violated. The catch moved to `ReservationService`, outside the transaction boundary, where recovery is actually possible, and is now a backstop that should never fire. **Verified under real concurrency, not sequentially:** 20 threads with distinct orders against 10 units gave 10 APPLIED and 10 INSUFFICIENT_STOCK with `reserved` exactly 10 and 10 ledger rows; 40 threads gave 10 and 30 with the same end state; **20 threads replaying one order id gave 1 APPLIED, 19 ALREADY_APPLIED and exactly one ledger row**, with zero errors in all three. Sequentially: reserve lowers available but not on_hand, a replay is a no-op that does not even increment `version`, an over-reservation is refused without a write, confirm drops both quantities leaving availability unchanged, and release restores the hold. **Known limitation, recorded not overlooked:** the executor resolves a variant's stock with `findFirst()` over its rows, which silently picks one warehouse. Correct with the single seeded `DEFAULT` warehouse and wrong the moment a second exists — allocation across warehouses is real logic `database-design.md` defers, and this is where it will need to land. **`ALREADY_APPLIED` returns 200, not 409**: a replay must leave the caller in the same state as the first delivery, and a 409 would make TASK-076's retrying consumer treat success as failure. | TASK-074, TASK-072, TASK-073, TASK-076, TASK-006 |
| 2026-10-11 | v6.5 | NOTE on TASK-075, with two CLARIFICATIONS. **`ProductDeleted` does not exist and nothing can be deactivated.** The task says "consume ProductDeleted to deactivate it", but `kafka-events.md` mentions no such event — TASK-068 established that catalog publishes only `ProductCreated` and `ProductUpdated`, rendering archive as `ProductUpdated` with `status: ARCHIVED` — and `inventories` has no `is_active` column. **No inventory action is taken on archive, deliberately:** archiving a product is a catalog decision, the units are still physically in the warehouse, and hiding the row would conceal real stock from whoever has to write it off or ship outstanding orders. Catalog already prevents sale, returning 404 on the storefront and `purchasable: false` over gRPC. Verified: archiving a product left all three rows and all 40 units untouched. **`ProductUpdated` is consumed for a different reason** — it carries the full current state, so treating both event types as "ensure a stock row exists per variant" makes the consumer convergent: a variant added to an existing product gets its row, and a consumer that missed an event catches up from the next one rather than needing a replay. Verified by adding a third variant to an existing product. **The full retry topology stays with TASK-151**, which owns retry topics and dead-letter routing. Here a malformed message is logged and skipped, which `kafka-events.md` classes as the correct treatment for non-retryable failures — "retrying these wastes time and blocks the partition behind a message that will never succeed." Verified: a deliberately malformed message was skipped and the consumer stayed at lag 0. **Idempotency uses `INSERT … ON CONFLICT DO NOTHING`, not a caught constraint violation.** TASK-074 demonstrated why: a violation marks the transaction rollback-only and the commit throws even when the exception is caught. Not causing the violation beats handling it. This is also stronger than an upsert-with-values would be — a replayed `ProductCreated` carries no stock information, and `DO UPDATE` would have reset a row holding 40 units to zero. Verified by republishing a handled event verbatim: no new rows, and the 40 units survived. `auto-offset-reset: earliest` because a new consumer group has no committed offset and `latest` would silently skip every product published before the consumer existed — on first start it drained 12 leftover messages into 6 rows, the repetition collapsing exactly as the composite key intends. `ack-mode: record` with auto-commit off, so a crash mid-handling redelivers rather than silently skipping. **A note on the verification itself:** the first redelivery test was invalid and reported as such — the message selected by a `ca-rot` slug match came from an earlier incarnation of that product with different variant ids, so the two rows it created were correct rather than a failure. Re-run against a message whose variants already had rows, it passed. | TASK-075, TASK-068, TASK-072, TASK-074, TASK-151, TASK-008 |
| 2026-10-11 | v6.6 | NOTE on TASK-076, containing a **DEFECT in the schema that three Phase 0 documents specify identically**, and a bug of my own found by it. **`UNIQUE (reference_type, reference_id, type)` cannot support a multi-line order.** `database-design.md`, `kafka-events.md` and `service-communication.md` all state that three-column form, and TASK-072 implemented it faithfully — but `OrderCreated` carries an `items` array, and one order writes one `RESERVE` row per variant, so the second line violates it. **V3 widens the key to include `variant_id`**, which preserves the guarantee that matters (a replayed `OrderCreated` still cannot reserve the same variant twice) while permitting the several lines an order legitimately has. **It had already produced a latent bug in TASK-074:** the reserve endpoint's pre-check was `exists(ORDER, orderId, RESERVE)`, so reserving a second variant against the same order returned `ALREADY_APPLIED` and silently reserved nothing. The concurrency tests missed it because every thread used a distinct order id. Verified after the fix: a two-line order writes two `RESERVE` rows. **A second defect, mine, found while writing this task:** `attemptOrder` originally applied each line as it went and returned on the first failure — but **returning normally from a `@Transactional` method commits**, so a three-line order failing on line three would have committed the first two reservations for a rejected order. Only a thrown exception rolls back. Rewritten in **two passes**: lock and check every line, then apply. The failure path has written nothing, so committing it is safe, and the failure event commits with it. Verified: a three-line order failing on the last line left zero `RESERVE` rows and the other two variants untouched. **Reservation events are written to the outbox inside the reservation's own transaction**, via a publisher with `Propagation.MANDATORY`. Stock held with no event leaves `order-service` waiting forever with inventory locked against an order; an event with no stock held is the reverse. MANDATORY makes a separate transaction a startup error rather than a silent inconsistency. **Variants are locked in sorted order** — two orders containing the same two variants in opposite sequence would otherwise deadlock, each holding the row the other needs. **`order-events` is declared by a consumer**, which is unusual: `order-service` owns it and arrives in Phase 9, so nothing would otherwise create it under the broker's auto-create-disabled policy. Declaring it here pins the 6 partitions `kafka-events.md` specifies so Phase 9 inherits the right shape. The `OrderCreated` contract is written against the document rather than a running producer, and was exercised by publishing messages by hand. The listener **sums quantities per variant** rather than overwriting, so an order listing one variant on two lines holds both. **Second copy of the outbox relay**, after catalog's — extraction to `common` is now a real candidate alongside `JwtDecoderConfig`, and belongs in a task of its own. **Verified end to end:** a single-line order reserves and emits `InventoryReserved`; a three-line order failing on its last line reserves nothing and emits one `InventoryReservationFailed` naming the variant with `requested 99, available 2`; a two-line order succeeds with two ledger rows; a verbatim redelivery leaves the totals unchanged; and all four events reached `inventory-events` keyed by variant with the documented payloads. | TASK-076, TASK-072, TASK-074, TASK-075, TASK-008, TASK-006 |
| 2026-10-11 | v6.7 | NOTE on TASK-077, with a **CLARIFICATION that removes half the task**, a **contradiction of a stated rationale in `kafka-events.md`**, and a **gap that blocks TASK-078**. **`PaymentFailed` is not consumed and inventory subscribes to no payment topic.** The task says "consume OrderCancelled and PaymentFailed", but four things in `kafka-events.md` say otherwise: the topics table lists `payment-events`' consumers as `order-service` and `notification-service`; no `inventory-service.payment-events` group is defined; the document states "`order-service` consumes both and decides what they mean — the money boundary stays one-directional"; and its own `OrderCancelled` example carries `reason: "PAYMENT_FAILED"`. The payment path already reaches inventory, translated into a cancellation. **`PaymentFailed` also carries no items**, so there is nothing in it to release, and since nothing is ordered across topics, consuming both would be two uncoordinated release paths racing. One listener, on `order-events` only. **The release is driven by the LEDGER, not the event payload — which contradicts the reason `kafka-events.md` gives for that payload.** The document says `OrderCancelled` carries `variantId` and `warehouseId` "so `inventory-service` can release the reservation without looking anything up". That is only safe when a reservation actually happened, and **the commonest cancellation in this system is one caused by a reservation that failed** — `order-service` hears `InventoryReservationFailed` and cancels — at which point `OrderCancelled` arrives listing items that were never held, because TASK-076 is all-or-nothing. Two distinct failures follow. Where the variant has no holds, `quantity_reserved` goes negative and `ck_inventories_reserved_not_negative` kills the transaction, so the message churns and is dropped. **Where the variant holds stock for a different order, the constraint PASSES**, the other order's hold is silently reduced, and the same units become sellable twice — an oversell with no error and no log line. Both were demonstrated: a cancellation naming A:5 and C:99 wrote zero movements, and with a second order holding 10 of A, that hold stayed at 10. Reading one's own `inventory_transactions` is not the lookup the document warns against; that warning is about cross-service calls. **"Order completion" is `OrderShipped`**, not `OrderConfirmed` — confirmation is exactly when stock must stay held — and not `OrderDelivered`, by which point the units are long gone. Its payload has **no items either**, so the ship path must be ledger-driven regardless; one method serves both with the movement type as a parameter. Closing on "RESERVE rows not already closed by a RELEASE **or a SHIP**" makes a cancellation after shipment a no-op for free, verified. **No two-pass check-then-apply in `closeOrder`, unlike `attemptOrder`**, and the reason is worth recording: that structure exists because a reservation can be *rejected*, and v6.6 showed a partial apply would commit. Nothing here can be rejected — a hold that exists can always be given back, and `ck_inventories_reserved_within_stock` guarantees `on_hand >= reserved`, so anything reserved can also be shipped. The sorted lock order is kept, for the deadlock reason, not the rollback one. **RESERVE is stored negative** (signed by effect on sellable stock, v6.4), so the quantity held is `-row.getQuantity()`; passing the stored value through would have *added* to `quantity_reserved`. **New `lockByVariantAndWarehouse`**: the close path knows its warehouse because the RESERVE row recorded it, so it returns stock to the warehouse the hold came from. This resolves v6.4's `findFirst()` limitation for the close path specifically — the reserve path still guesses, and still needs the allocation logic `database-design.md` defers. **Nothing is published on release or ship, deliberately.** `inventory-events` defines `InventoryUpdated`, `InventoryReserved` and `InventoryReservationFailed`; there is no `InventoryReleased`, its only consumer is `order-service`, and `order-service` caused the cancellation. TASK-076 published because order-service *needs* the reserve outcome to decide CONFIRMED versus cancelled; nothing waits on a release. Same reasoning v5.8 used for categories and images — emitting it would invent a contract. **`InventoryUpdated` consequently still has no producer anywhere**, and no task owns giving it one. **GAP that will block TASK-078: inventory has no supported way to acquire stock.** `RECEIPT` and `ADJUST` exist in `TransactionType` and in `ck_inventory_transactions_type`, but no endpoint, consumer or service method produces either — `StockMovementController` exposes only reserve, confirm and release, and `ProductCreated` creates rows at `quantity_on_hand = 0`. Verifying this task required a direct `INSERT`, and the Phase 7 test suite will need the same workaround or a goods-receipt path. Not in any Phase 7 task. **`case null ->` in a switch is Java 21**, a disabled preview feature on 17; the null is guarded before the switch instead. `--enable-preview` was rejected as a fix because preview class files pin the exact JVM major version at runtime. **Verified end to end, every case against the database rather than a response:** a two-line order cancelled returns both holds with `on_hand` untouched and exactly two `RELEASE` rows; a redelivered cancellation leaves totals at zero rather than negative; a cancellation for a failed reservation writes nothing; **the same with another order holding the variant leaves that hold intact**; `OrderShipped` drops `on_hand` and `reserved` together so availability is unchanged; a cancellation after shipment is refused; and `warehouseId` inside `OrderCancelled`'s items is tolerated by a record with no component for it. Zero errors, zero version conflicts and zero rollbacks across all six. | TASK-077, TASK-074, TASK-076, TASK-078, TASK-008, TASK-006 |
| 2026-10-11 | v6.8 | NOTE on TASK-078, which **closes Phase 7** with the first tests `inventory-service` has ever had — TASK-071 to TASK-077 were all verified by hand — and which **found two defects, one of them mine and the more instructive**. **62 tests in 8 classes:** 9 pure-unit arithmetic, 8 schema and constraints, 10 single-variant movements, 11 whole-order reservation, 10 order closure, 5 concurrency, 6 product events, 3 with a real broker. **DEFECT 1, in production code, found while writing the product-event tests:** `ProductEventListener` switched on `envelope.eventType()` with no null guard, so a message that parsed and had a payload but no eventType threw `NullPointerException` **outside** the try, escaped the listener, and was retried ten times before the error handler dropped it. `OrderEventListener` already guarded this — the guard was added in TASK-077 only because `case null ->` is a Java 21 label and a disabled preview feature on 17 — so the two listeners differed for no reason. Fixed. **DEFECT 2, in my own test configuration, and the finding worth keeping: `src/test/resources/application.yml` REPLACES `src/main/resources/application.yml`, it does not merge with it.** Spring Boot resolves `classpath:/application.yml` to the **first** match on the classpath and `target/test-classes` precedes `target/classes`, so the main file was never read during tests and its entire `spring.kafka.consumer` block vanished. Boot supplies **no default** for `auto-offset-reset`, so it fell through to **Kafka's own default of `latest`** — and a fresh group with `latest` seeks to the end of the log the moment it resolves its position, permanently skipping anything produced before that. The Kafka wiring test consequently sat assigned to all three partitions of `order-events` and silently ignored a record that had been produced and acknowledged, which cost two rounds of wrong diagnosis (a send/assignment race, then an unchecked producer future) before the config hole was found. Confirmed independently from the log: `Exposing 1 endpoint beneath base path '/actuator'` where the main file's `include: health,info` would give two. `ack-mode: record` and `enable-auto-commit: false` were absent for the same reason, which means **the suite was not exercising the two settings v6.5 cites as the reason at-least-once delivery is safe here**; both are now set in the test file. **`catalog-service` has the identical structure** and is unaffected only because it has no consumers — the next service that adds a `@KafkaListener` will hit this. **A second, distinct Kafka wiring fault, also real:** `spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}` in `@TestPropertySource` is resolved when the property is first read, and the listener containers start **during** context refresh, racing the embedded broker that sets that system property — so the consumers went to the dead port while the relay's `KafkaTemplate`, used later from the scheduler thread, got the right address. `@EmbeddedKafka(bootstrapServersProperty = "spring.kafka.bootstrap-servers")` removes the placeholder rather than trying to win the race. **The test config pins `listener.auto-startup: false` and `admin.auto-create: false` by default**, and `bootstrap-servers` to a dead port, for a specific reason: the real default is `localhost:9092`, which during a local test run **is the dev broker** — the test context would otherwise join `inventory-service.order-events` and `.product-events` for real, consume live messages into the test database, and take them away from the running service. **`jsonb` is not text-preserving.** PostgreSQL decomposes the JSON and re-serializes on `::text` with a space after every colon and keys reordered by length then bytewise, so three payload assertions written as substring matches failed against correct events. Replaced with `payload ->> field` extraction, which is also strictly stronger: `contains("\"quantity\":10")` matches a stored 100. **No test class is `@Transactional`, deliberately** — the executor runs `REQUIRES_NEW`, so a test transaction would be a different transaction from the one under test and rolling it back would discard work production code commits, hiding the exact commit semantics v6.6 was built around. Isolation is `@BeforeEach` deletes instead. **`Inventory` has no public constructor** because rows are created by `createIfAbsent`'s native INSERT and only ever hydrated by Hibernate, so the arithmetic tests set fields by reflection rather than adding a constructor that exists only for tests; one of them **asserts that `release()` drives `quantity_reserved` negative**, deliberately pinning wrong-looking behaviour, because that unguarded domain method is the premise TASK-077's ledger-driven design rests on and a later guard should fail loudly rather than make the ledger check look redundant. **The concurrency tests are what the phase needed:** 20 threads for 10 units gave exactly 10 APPLIED, 10 INSUFFICIENT_STOCK, `reserved` of 10 and 10 ledger rows with no caller erroring; 40 threads reached the same end state; 20 deliveries of one order id wrote exactly one row; twenty orders locking the same two variants in **opposite** declaration order did not deadlock, which without `attemptOrder`'s sorted lock order would surface as a `DeadlockLoserDataAccessException` no retry loop here catches; and a release and a shipment racing for one hold closed it exactly once — a case where the **constraints rather than the lock** are what make it safe, since `closeOrder` reads the ledger before taking the lock and the loser violates either the unique key or `ck_inventories_reserved_not_negative`. **The goods-receipt gap recorded in v6.7 bit exactly as predicted:** every fixture inserts stock rows directly, because `RECEIPT` and `ADJUST` exist in the enum and the CHECK constraint but no endpoint, consumer or service method produces either, and `ProductCreated` creates rows at zero. **`@EmbeddedKafka` rather than the Testcontainers Kafka the task description names**, on catalog's recorded trade-off: about one second against twenty, on a suite that runs on every push. The relay test's property overrides give it a **second Spring context**, so context startup is paid twice; startup is 35–55 seconds with a reproducible 17–24 second gap between Spring Data finishing and actuator starting that is **not** warm-up and whose cause is recorded as unknown rather than guessed at. | TASK-078, TASK-070, TASK-074, TASK-075, TASK-076, TASK-077, TASK-155 |
| 2026-10-12 | v6.9 | NOTE on TASK-079, with a **CLARIFICATION that resolves one of the task's own conditionals**, a **sequencing consequence**, and the **first test of the customer side of the two-domain boundary**. **The task's third clause resolves to "no."** It says "and the address hierarchy if TASK-051 placed it here" — Q-004 was resolved on 2026-09-19 (v1.1) in favour of a dedicated `address-service`, against the recommendation TASK-051 offered, and that service has owned `countries`, `provinces`, `districts` and `wards` since Phase 5. `customer_addresses` **does** belong here: `database-design.md` assigns `customers`, `customer_addresses` and `outbox_events` to this service and states plainly that "`customer_addresses` lives in `customer-service`; the hierarchy lives in `address-service`." **Consequence for Phase 8's shape: TASK-056 (Customer address book APIs) is marked "Deferred to Phase 8" by v4.7** precisely because this service did not exist during Phase 5, so creating it unblocks a Phase 5 task that the Phase 8 listing does not show. It needs a home after TASK-080 and before TASK-082. **This is the first service in the project to verify a CUSTOMER token, which makes the skeleton genuinely new rather than a fifth copy.** `catalog-service`, `inventory-service` and `api-gateway` all trust the internal issuer's key alone — the gateway's own comment says a customer token on an internal route fails signature verification there — and the gateway's `securityMatcher` covers only `/api/v1/internal/**` and `/api/v1/admin/**`, with chain 2 permitting everything else. **Storefront routes therefore reach this service unauthenticated and it is the only check.** `CustomerTokenProperties` reads `ministore.customer-token`, not `ministore.internal-token`. **No `JwtAuthenticationConverter`, deliberately:** `authentication.md` specifies the customer token as carrying "No roles, no permissions. A customer is authorized by ownership — checked against `sub` in the service, never from a claim", so a perms-mapping converter would map nothing and `@EnableMethodSecurity` has nothing to enforce. TASK-080 compares the subject to the row it is about to return. **This also weakens the `JwtDecoderConfig` extraction case rather than strengthening it:** v6.3 declined extraction at the fourth copy, and this is nominally the fifth — but it is a *different* decoder for a different issuer with no converter, so a shared `common` component would have to support two token domains, not one repeated configuration. **The decoder is wired from the skeleton onwards**, unlike TASK-071, whose skeleton had no authentication mechanism at all and whose entry point consequently answered 403 where 401 was correct (v6.1, resolved in v6.3). Verified here: both a missing token and a malformed bearer return **401**, with `WWW-Authenticate: Bearer` present, which is what makes 401 rather than 403 the answer. **Nothing to provision:** `ministore_customer` and `customer_user` have existed since Phase 2 via `infra/postgres/init/01-create-databases.sh`, and `CUSTOMER_DB_PASSWORD` was already in `.env.example`; only the URL, user and port lines were added. Port **8096**. **No gRPC** — no service calls customer-service over it — **no Kafka** (TASK-081), **no Redis**, and **no gateway route**, following TASK-071's precedent that routes arrive with the endpoints. Flyway is enabled against an empty `db/migration`, which logs "No migrations found" and starts cleanly; that is proven rather than assumed, since inventory's TASK-071 skeleton had exactly this shape. **The two-domain boundary was tested in both directions, which has never been possible before:** a real customer token obtained from `customer-auth-service` returned **404** on `customer-service` — token verified, past security, reached routing, with no endpoints yet — and **401** on both `inventory-service` and `catalog-service`, refused on signature. A token-shaped string signed by nobody returned 401. The 404 is the load-bearing result: it confirms `CUSTOMER_AUTH_ISSUER` and `CUSTOMER_AUTH_AUDIENCE` in `.env` match what this service validates, two independently-edited entries never previously checked against each other, and that `iss`, `aud`, `typ` and `sub` are exactly as `authentication.md` specifies. Two throwaway accounts were registered through the service's own public endpoint to get that token and were deleted afterwards along with their outbox rows; the two pre-existing accounts were left untouched. **A BLOCKER for TASK-081 found while doing it:** `customer-auth-service` has an `OutboxEvent` entity and repository but **no Kafka dependency, no `KafkaTemplate`, no relay, and no `correlation_id` column** — the gap v5.8 recorded for it is still open. Its `CustomerRegistered` rows from 2026-09-23 and 2026-09-28 have `published_at IS NULL` and nothing exists that could publish them. TASK-081 consumes that event, so it needs either a relay added to `customer-auth-service` first or hand-published messages as in TASK-076 and TASK-077. | TASK-079, TASK-056, TASK-051, TASK-071, TASK-080, TASK-081, TASK-007 |
| 2026-10-13 | v7.0 | NOTE on TASK-080, which **reconciles two conflicting specifications of the same table** and lands the first ownership-based authorization in the project. **TASK-080's description and `database-design.md` disagree in both directions.** The task names `gender`, `avatar` and `status`, which the document's `customers` table does not have; the document has `email` and `default_address_id`, which the task does not name. Resolved column by column rather than by picking a winner. **`email` is included** because the document's note is load-bearing — "Replica for display and search. NOT the source of truth — updated by event" — and TASK-081 is what maintains it. **`gender` is included** as a nullable `VARCHAR(10)` with `ck_customers_gender` closing the values to MALE / FEMALE / OTHER; nullable because nothing about buying groceries requires disclosing it. **`avatar` is included as `avatar_url` with no upload endpoint**: the task asks only for get and update, and an upload mechanism is TASK-064's multipart-and-media-path machinery in `catalog-service`, which is not in scope here. **`status` is OMITTED, deliberately:** `customer_credentials.status` already exists with `CHECK (status IN ('ACTIVE','LOCKED','DISABLED'))` and is the auth domain's answer to whether a customer may act; a second status on the profile would be a second source of truth for one fact and the two would drift. **`default_address_id` is DEFERRED to TASK-056**, for two reasons: it is specified as a FK into `customer_addresses`, which does not exist yet, and it is **redundant** with the `UNIQUE (customer_id) WHERE is_default` partial index the same document specifies for that table — two mechanisms for one fact, and TASK-056 should settle which survives. **The id is not generated here**, unlike every other entity in the project: `TokenService` sets the token subject from `credential.getCustomerId()`, the document specifies `customers.id` as that same value, and the chain was verified end to end. That identity is what makes the ownership check possible with no cross-service lookup. **Authorization is ownership, not permissions, and the project already had everything needed.** `authentication.md` specifies the customer token as carrying "No roles, no permissions. A customer is authorized by ownership — checked against `sub` in the service, never from a claim", so there is no `@PreAuthorize` and `@EnableMethodSecurity` stays absent. `CurrentUser.id()` in `common` — written for audit records in Phase 4 — already returns the subject as a UUID, and `GlobalExceptionHandler` already maps Spring's `AccessDeniedException` to 403 with the house `ErrorResponse`. No new exception type was needed. **The check lives in the service, not the controller**, so every path into the data passes through it, and the repository lookup uses the CALLER's id rather than the path variable — so even a bypassed check could not reach another row. **Two route shapes on purpose:** `/me` is the contract the storefront should use, since the token already carries the id and making the client repeat it invites exactly the mistake the check exists to catch; `/{customerId}` exists because the task's expected result, "accessing another id returns 403", is only testable if an id can be supplied. **Verified against the database and the wire:** `/me` and `/{own id}` return identical 200 bodies; **another customer's REAL id returns 403**, not a disguised 404; **a random UUID also returns 403, not 404**, which proves ownership is checked before existence and so the endpoint cannot be used to probe which customer ids exist; an update sets all five permitted fields while leaving `email` and `created_at` untouched and bumping `updated_at`; a future date of birth, a malformed phone, a blank name, a missing name and `gender: "ROBOT"` are each 400, and after all five rejections the row was byte-for-byte as the valid update left it; `"phone": ""` stores NULL rather than an empty string; a missing profile is 404 `RESOURCE_NOT_FOUND`; and an absent token is 401 both directly and through the gateway, while `/api/v1/auth/customers/**` still reaches `customer-auth-service` rather than colliding with `/api/v1/customers/**`. **`PUT` is a full replace and that is intentional:** the verification confirmed a payload omitting `gender` and `dateOfBirth` clears them. TASK-131's profile page must therefore send the complete object. The alternative is `PATCH` with a nullable-wrapper DTO; what was rejected is a half-and-half endpoint where some omissions clear and others do not. **Nothing creates profile rows yet** — that is TASK-081, and `customer-auth-service` still has no outbox relay (v6.9), so `CustomerRegistered` never reaches Kafka. Every real customer will 404 on these endpoints until both exist, and this task's verification used a hand-inserted row for the same reason inventory's tests do. Making update create-on-first-write was rejected: it would paper over the missing event. **`CUSTOMER_URI` was deliberately not added to `.env`:** the gateway's `${CUSTOMER_URI:http://localhost:8096}` default is correct, and `CATALOG_URI`, `INVENTORY_URI` and `ADDRESS_URI` are all absent too — adding one would have left a different three inconsistent. | TASK-080, TASK-056, TASK-081, TASK-079, TASK-131, TASK-007, TASK-006 |
| 2026-10-14 | v7.1 | NOTE on TASK-081, which **closed a producer that had never worked** and in doing so made the project's first complete event chain. The task is "consume CustomerRegistered to create the profile row idempotently", but the consumer was the easy half: `customer-auth-service` had an `OutboxEvent` entity and repository and **nothing to publish with** — no Kafka dependency, no `KafkaTemplate`, no relay, no `@EnableScheduling`, no `correlation_id` column, and `customer-events` never declared under a broker with auto-create disabled. Its two `CustomerRegistered` rows from 2026-09-23 and 2026-09-28 had sat at `published_at IS NULL` for three weeks. **Delivered in two stages, deliberately**: producer first, then consumer, so a silent failure would localise to one half — the lesson from v6.8, where a failing Kafka test could not be attributed for two rounds. **V2 closes the v5.8 gap** with `correlation_id VARCHAR(64)`, nullable, and the two pre-existing rows correctly stayed NULL: they were written before the column existed and inventing an id for them would be worse than admitting there isn't one. **Third copy of `OutboxRelay`** after catalog and inventory, and **fifth of `JwtDecoderConfig`** across the project; v6.6 called extraction "a real candidate" and it is now overdue, but it still needs its own task because moving it touches three services in one commit. **Idempotency is `INSERT … ON CONFLICT (id) DO NOTHING`**, and the reasoning is sharper here than v6.5's: TASK-080 lets a customer edit their own profile, so `DO UPDATE` would reset `full_name` to the registration value and wipe the phone, gender, date of birth and avatar they had since set. **Tested rather than asserted:** a profile was edited, the original event republished with its original values, and the edits survived with no duplicate row — `DO UPDATE` would have reverted all three fields. **`auto-offset-reset: earliest` is load-bearing and visibly so:** the log shows "Resetting offset for partition customer-events-0 to position offset=0", and `latest` would have skipped both stranded customers permanently. **Verified end to end:** the topic exists with the specified 3 partitions; the message key matches `payload.customerId` on both messages, so per-customer ordering holds; the envelope carries `eventType`, `schemaVersion: 1`, `aggregateType: Customer`; the payload carries exactly the four documented fields; **both stranded events published and both profiles were created automatically with no intervention**, which is the strongest available evidence for the relay because it published rows it never saw written; a live registration produced a profile within the poll interval; and an `X-Correlation-Id` header travelled into the outbox row and onto the topic. **A GAP found while verifying, affecting every consumer in the project:** the correlation id is stored and transmitted correctly but **never restored into the consuming service's MDC**. The producer logs `[task081-1792250919]`; the consumer logs `[no-id]` for the very event it caused. So a user action is traceable through the producing service and the topic but not through any consumer, which is half of what v5.8 added the column for. Belongs to TASK-147 or TASK-152; it applies equally to inventory's two listeners and catalog's. **`registeredAt` is read but not stored**, since the schema gives `customers` only `created_at` — which is when the profile row appeared, not when the account was created. Normally milliseconds apart; here three weeks, which is a useful reminder that "when did this customer join" is a question for the auth domain. **Eventual consistency, stated plainly because the task asks for it:** registration completes before the profile exists, and that is acceptable because nothing in the registration response depends on the profile, the window is bounded by the relay's poll interval, and the outbox commits the event in the same transaction as the credential row — so "registered but no profile yet" always resolves, even across a crash. **Three environment failures cost more time than the code did, and two masqueraded as code failures.** `start-all.sh` reported `ready on 8091` for a JVM that had **failed to start**, because its probe only checks that something answers the port — and the thing answering was a 35-minute-old process with none of the new code; V2 had applied because Flyway runs during context refresh while the web server binds at the end, so the migration committed and the application then died. Separately, `stop-all.sh` reported all seven ports `already free` while seven JVMs held them, so a later restart failed on all seven — its `netstat` pattern does not match the output format on this machine. And the Docker VM SIGKILLed postgres, kafka and mongo mid-verification, with Docker's reported memory dropping from 7.77 GB to 5.69 GB alongside twelve containers from an unrelated project. **Both scripts need fixing before Phase 9 makes it eight services:** the readiness probe should assert on the `Started …Application` log line or the pid it launched, and the stop should verify the port is actually free rather than trusting its own grep. | TASK-081, TASK-080, TASK-038, TASK-147, TASK-152, TASK-008 |
| 2026-10-17 | v7.2 | NOTE on TASK-056, the Phase 5 task v4.7 deferred into Phase 8, containing **a task description made stale by a change in the real world**, the project's **first synchronous REST call between services**, and the **sixth instance of Boot 4's autoconfiguration split**. **The district tier no longer exists.** TASK-056 says "validate the ward truly belongs to the stated district, province, and country", but Vietnam's 2025 administrative reform abolished the district level and `address-service`'s V2 dropped the table — the hierarchy is country → province → ward. `database-design.md`'s `customer_addresses` already agreed; only the task text lagged. Validation is two links, not three. **The request carries all three codes even though the ward alone identifies the others, and that redundancy is the point.** Deriving province and country from the ward would be simpler but would make the task's own expected result vacuous — nothing could disagree — and more importantly the 2025 reform *moved wards between provinces*, so a client holding stale hierarchy data would silently file an address under a province the ward no longer belongs to. The server resolves the ward and compares; a mismatch is a 400 whose message names the truth — "Ward 101 belongs to province 1, not 79" — because "invalid address" gives a client nothing to correct. **`address-service` gained a resolve endpoint**, `GET /api/v1/addresses/wards/{wardCode}`, returning ward, province and country codes *and names* in one call. It does validation and denormalization together, which is what `customer_addresses` needs: `database-design.md` requires the three names copied in so that "rendering one address needs four names" never becomes four cross-service calls. Public like the rest of that controller, since it is the same published reference data and requiring a token would break the guest-checkout case its SecurityConfig exists to allow — so Q-003's propagate-the-user-token rule does not apply, because this call needs no authorization. **It is deliberately NOT cached, unlike the three list endpoints**, and the second reason matters more than the first: `service-communication.md` calls this edge "written rarely, not a hot path" and three primary-key lookups are cheap, but `CacheConfig` still uses `GenericJacksonJsonRedisSerializer` — **the exact serializer TASK-067 had to replace in catalog** because it writes no `@class` and every cache hit returned a `LinkedHashMap`. That is invisible in `address-service` only because the hierarchy tables are empty; **the first time TASK-053 seeds real data, these three caches will hold their first non-trivial values.** Adding a fourth cache on top of a known crack was the wrong trade. Recorded for TASK-053 or TASK-057. **The project's first synchronous service-to-service REST call.** Everything before this was Kafka or gRPC, so `AddressHierarchyClient` had no pattern to copy. A 404 from `address-service` becomes a **400** here, not a 404: the ward the customer sent is what is wrong, and answering 404 would imply the address being created does not exist. `address-service` being unreachable is distinguished from bad input and surfaces as a 500, because "try again" and "fix your ward code" are different instructions. **Boot 4's per-technology autoconfiguration split, for the SIXTH time** — after `starter-flyway` (v2.1), `starter-cache` and `RedisCacheManagerBuilderCustomizer` (v5.7), `starter-kafka` (v5.8), and `@AutoConfigureMockMvc` in `spring-boot-webmvc-test`. `spring-web` arrives via `common` and provides the `RestClient` class, so the code **compiled**; `RestClient.Builder` has no bean without `spring-boot-starter-restclient`, so the application **failed to start**. That is the signature of every one of the six: compiles, then no bean. The cheap pre-emptive check is to find which jar declares the autoconfiguration before writing the code. **The default flag is enforced by the database**, `UNIQUE (customer_id) WHERE is_default` — a partial index permitting zero and forbidding two, the same mechanism catalog uses for a product's primary image. It dictates write order: clearing the old default must precede setting the new one, or the second statement is rejected. Three rules sit on top. The **first address a customer saves becomes the default regardless of the request**, because the index permits zero defaults but a customer with addresses and none is a checkout dead end. **`isDefault: false` on the current default is ignored** — the default moves, it does not vanish. And **deleting the default promotes another**, which is TASK-064's defect avoided by precedent: removing a product's primary image left zero primaries, and the fix there was the same promotion after the delete flushes. **Ownership scoping follows TASK-080 with one deliberate difference: a foreign address answers 404, not 403.** In TASK-080 the path held the caller's own customer id, which they plainly know, so 403 leaked nothing; here it holds an address id that may belong to someone else, and 404 refuses to confirm it exists. Every query is keyed by `(id, customerId)` so a guessed id cannot reach another row even if a check above it were bypassed. **A profile is required before an address can be saved**, checked explicitly rather than left to the foreign key, because a constraint violation would surface as a 409 that tells the caller nothing — and a missing profile means only that `CustomerRegistered` has not been consumed yet. **Verified against the database and the wire, using a throwaway hierarchy fixture of one country, two provinces and three wards, deleted afterwards:** a ward from province 1 claimed under province 79 returned 400 `HIERARCHY_MISMATCH` naming province 1; the same ward with country `US` returned 400 on the second link; the first address became default despite the request saying otherwise; the stored names were the resolved ones rather than anything the client sent; a second address with `isDefault: true` demoted the first with exactly one default remaining; deleting the default promoted the other and left one row with one default; and a second customer's address id returned **404 on both PUT and DELETE** with no leakage and no damage to either row. Two provinces rather than one was the point — a mismatch had to be a genuine disagreement, not a pass by virtue of everything being invalid. **The feature is correct, tested, and unusable.** `countries`, `provinces` and `wards` are empty again and **TASK-053 has no date**, so every address creation returns 400 `UNKNOWN_WARD` until that dataset lands. TASK-056 being deferred once already is how it sat stranded for a month; it is finished now, but Phase 8 should not be read as complete while its address book cannot accept an address. **Three environment faults cost more time than the code**: `start-all.sh` reported `ready` for a JVM that had failed to start, because its probe only checks that something answers the port; `stop-all.sh` reported all seven ports `already free` while seven JVMs held them, so later restarts failed on all seven; and three of my own instructions showed existing lines as context inside a block meant to be pasted, which deleted `OutboxEvent`'s getters, added a stray brace, and duplicated `listWards`. Both scripts need fixing before Phase 9 makes it eight services. | TASK-056, TASK-053, TASK-079, TASK-080, TASK-064, TASK-067, TASK-033, TASK-007, TASK-006 |
| 2026-10-17 | v7.3 | NOTE on TASK-082 with a **CLARIFICATION closing TASK-083 as already satisfied**. **TASK-083 requires no work.** Its expected result is "decision with reasoning in `docs/database-design.md`", and Q-006 was resolved on 2026-09-19 (v1.1) — Redis carts with TTL, PostgreSQL wishlists — with `database-design.md` already carrying the Redis key design (`cart:guest:{guestToken}` at 30 days, `cart:customer:{customerId}` at 90), the Hash value shape, and the reasoning, and `caching.md` carrying the two-instance rationale. This is the TASK-059 pattern v4.8 recorded: a decision task whose output predates it. Marked Done by confirmation, not by re-deciding. **cart-service is the first service to span two datastores** — PostgreSQL for wishlists (TASK-087), Redis for carts — running two connection pools deliberately, which `database-design.md` calls out. **The most consequential line in the whole skeleton is the Redis port.** Carts connect to `redis-state` on **6380**, not `redis-cache` on 6379. `caching.md` is explicit: `redis-cache` runs `allkeys-lru` where "evicting is correct — a dropped entry is refetched", `redis-state` runs `noeviction` with AOF `appendfsync everysec` where "evicting is data loss — a dropped cart is gone". The trap is that **both `address-service` and `catalog-service` point at 6379**, so copying an existing service's Redis block would have silently placed carts in the instance that discards data under memory pressure — and health would have reported UP either way. **Verified by evidence rather than by configuration**: the cart process holds an ESTABLISHED connection to 127.0.0.1:6380, that instance reports `maxmemory-policy noeviction`, and 6379 reports `allkeys-lru`. No `@EnableCaching` and no `CacheConfig` here either — Redis is storage in this service, not cache, which also keeps it clear of the `GenericJacksonJsonRedisSerializer` defect v7.2 records for `address-service`; TASK-084 must still choose a serializer deliberately. **Cart paths are `permitAll` while the JWT decoder is still configured, and that combination is the design, not a contradiction.** TASK-086 is "Guest cart and merge on login" and the key design has a guest form, so a shopper must fill a cart before any login exists. The bearer filter runs regardless of authorization rules, so a customer token IS parsed when supplied and `CurrentUser.id()` yields the subject, while a guest simply has none — which is precisely the branch TASK-084 needs. Verified: an anonymous request to a cart path returns **404** (reached routing), a **malformed** token on the same path returns **401** rather than being treated as a guest, a non-cart path returns 401 from the `anyRequest().authenticated()` default, and actuator stays open. A broken credential is an error, not anonymity. **Fifth copy of `JwtDecoderConfig` + token properties, and the second verifying CUSTOMER tokens** after `customer-service`; the other three (`api-gateway`, `catalog-service`, `inventory-service`) trust the internal issuer. v6.3's reason for declining extraction still holds — a bean in `common` would exist wherever `common` is on the classpath and collide — but there are now two token domains, so any extraction must support both. Still its own task. **Nothing to provision:** `ministore_cart` and `cart_user` have existed since Phase 2, and `CART_DB_PASSWORD`, `REDIS_STATE_PASSWORD` and `REDIS_STATE_PORT` were already in `.env.example`. Port **8097**. No migrations yet — wishlists are TASK-087 — so Flyway runs against an empty `db/migration` and logs "No migrations found", which TASK-071 and TASK-079 already proved harmless. **Waiting on TASK-084:** TASK-196 is marked `Done (design only)` with "implementation lands in Phase 6 and Phase 8" and requires `currency` on the cart, one ISO 4217 code for every item in it. | TASK-082, TASK-083, TASK-084, TASK-086, TASK-087, TASK-196, TASK-067, TASK-009, TASK-005 |
| 2026-10-19 | v7.4 | NOTE on the local scripts, with a **CORRECTION to v7.2** and the **root cause of three separate episodes that each looked like a code failure**. **v7.2 is wrong where it says `stop-all.sh`'s `netstat` pattern "does not match the output format on this machine".** Tested directly, `grep -E ":$port +[0-9.:]+ +LISTENING"` matches and yields the correct pid for every service port. That diagnosis was asserted twice without being tested and should not have been recorded. **The real cause: WMI is disabled on this machine** — `HRESULT 0x80070422`, `ERROR_SERVICE_DISABLED`, confirmed independently when `Get-CimInstance` failed with the same error. **`taskkill` depends on WMI, so it fails with the misleading message "The service cannot be started, either because it is disabled or because it has no enabled devices associated with it" — and returns exit code 0.** All three scripts used `taskkill //PID "$pid" //F`, so **every kill since Phase 2 has been a silent no-op that reported success.** `Stop-Process -Id N -Force` uses the native Win32 API, needs no WMI, and frees the port instantly. This accounts for all three episodes in this session: `start-all.sh` printing `ready on 8091` for a JVM that had printed APPLICATION FAILED, because a 35-minute-old process was answering the port with pre-build code; a later restart failing to bind on all seven ports while `stop-all.sh` had reported them stopped; and V2 of `customer-auth-service` applying even though the application died, because Flyway runs during context refresh while the web server binds at the end. **Three fixes, all verified rather than assumed.** `start-all.sh`'s `wait_for_health` now requires `Started ...Application` in the current run's log **as well as** a 200 — each start truncates the log with `>`, so that line can only come from the process just launched — and it detects APPLICATION FAILED to answer immediately instead of timing out after 120 seconds, distinguishing a failed start from a timeout. Verified by replaying the real failing `customer-auth` log against both predicates: the old one returns "ready", the new one returns "FAILED TO START". All three scripts now **wait for the socket to be released** instead of assuming `sleep 1` is enough, and report loudly if it is still held after 15 seconds; `run.sh` exits 1 rather than starting into a doomed bind, which the other two deliberately do not do because they manage eight services and should not abandon seven for one. `stop-all.sh` confirms the port is free rather than trusting the kill's exit code, and no longer prints nothing at all when the kill fails — the message had hung off `&&` with no else branch, a silent failure in a script whose only job is reporting what it stopped. **Verified end to end:** a full stop-start cycle brought all eight services up with `Started=1 FAILED=0`, every pid from a single generation within 28 seconds, and **no `freeing port` line in any log** — meaning the ports were genuinely free when `start-all` ran, which has never been true before. **A related note on `catalog-service`, reverted and not retained:** an attempt to open `ProductLookup` to unauthenticated callers by replacing Boot's `jwtAuthenticationProcessInterceptor` **opened the entire gRPC server**, including the reflection service, which publishes the full schema. The `allRequests().authenticated()` clause had no effect for reasons not determined; the suspicion is the empty `jwt(jwt -> { })` customizer, since Boot's own version configures something there. Proven by comparison: with the bean, catalog answered OK without a token on `ProductLookup`, reflection and health; `inventory-service`, untouched, answered UNAUTHENTICATED on all three. Reverted and re-verified — catalog now matches inventory, and `/api/v1/shop/products` still serves 200 while `/api/v1/admin/products` still refuses with 401. **The lesson recorded rather than the workaround:** `authentication.md` already names this exact call as the propagated-user-token case and already says service-token issuance should be built here, "with the registry designed against a caller that actually exists". Opening the lookup was a shortcut around that, and it cost two failed attempts and a real exposure. The documented objection stands — propagation cannot serve guest carts, which have no token — but the answer is to build what the document deferred, not to weaken a boundary. **TASK-084 is therefore gated on service-token issuance**, which needs a `service_clients` registry that `database-design.md` does not yet define. | TASK-082, TASK-084, TASK-048, TASK-067, TASK-018 |
| 2026-10-19 | v7.5 | NEW TASK-197, with CLARIFICATIONS to TASK-084 and TASK-048. **TASK-197 — Service token issuance and the client registry** is added rather than absorbed into TASK-084, because it is a cross-cutting authentication mechanism that `order-service`, `payment-service` and `notification-service` will each need, and burying it inside a cart task would hide it from anyone reading the plan. **It is not new scope.** `authentication.md` decided the mechanism under TASK-048 and deferred only its construction, naming the trigger precisely: "The first genuine service-to-service call is `cart-service` → `catalog-service` for pricing, in Phase 8. That is the point at which issuance should be built, with the registry designed against a caller that actually exists." Phase 8 has now reached that call. The two things the document said were missing are still missing: `database-design.md` contains **zero** mentions of `service_clients`, `client_id` or `client_secret` across its 35 tables, and until TASK-084 there was no consumer against which to choose scopes. `internal-identity-service` already has a `TokenService`, so issuance builds on existing machinery rather than new. **TASK-084 is blocked on it, and the reason is specific.** `database-design.md` requires that "Adding a variant priced in a different currency is refused — `cart-service` compares the variant's currency against the cart's", and only `catalog-service` knows a variant's currency, so TASK-084 cannot implement its own currency rule without reaching catalog over gRPC. **Token propagation cannot serve that call**, for two reasons v7.4 records: a guest cart has no token to propagate — `cart:guest:{guestToken}` is in the same document and TASK-086 exists to support it — and propagation would require catalog to accept `aud: ministore-storefront`, which `authentication.md` forbids three paragraphs above where it recommends propagating. The documented mechanism is therefore self-inconsistent for this edge, and the resolution is the deferred one: the token belongs to the service, not the shopper, so it works identically for guests and logged-in customers. **The shortcut was tried and rejected on evidence**, not on principle: opening `ProductLookup` to unauthenticated callers opened the entire gRPC server including reflection, which publishes the full schema — see v7.4. That is now reverted and verified. TASK-197's expected result deliberately includes "the same call without a token still returns UNAUTHENTICATED", so a future implementation cannot satisfy the task by opening the door again. **Phase numbering is unaffected:** TASK-197 is appended after TASK-196 following that task's precedent, and sits logically before TASK-084 in execution order without being renumbered into Phase 8 — the plan files are append-only and TASK-084's dependency list stays as written, with this entry recording the ordering instead. | TASK-197, TASK-084, TASK-048, TASK-086, TASK-043, TASK-007, TASK-006 |
| 2026-10-25 | v7.6 | TASK-197 Stage 1 complete — the service-client registry and token issuance in `internal-identity-service`. `V3__create_service_clients.sql` adds `service_clients` (client id as primary key, BCrypt secret hash, display name, `scopes TEXT[]`, status with a CHECK of ACTIVE/DISABLED, `last_issued_at`, timestamps) with **no seed rows**: a secret or a hash in a migration lives in git history forever, so `cart-service` is registered by hand and its plaintext secret exists only in the git-ignored `infra/.env`. `scopes TEXT[]` with `@JdbcTypeCode(SqlTypes.ARRAY)` on a `String[]` is the project's **first Postgres array mapping**, and because `ddl-auto: none` validates nothing at startup it is now covered by a test that round-trips three scopes. `TokenService.issueServiceToken` mints `aud: ministore-internal`, `sub: svc:{clientId}`, `typ: service`, `scope: [...]`, signed by the same RSA key as dashboard tokens, TTL 10 minutes, and **no refresh token** — a service always holds its own credentials, so renewal is re-authentication. **The defect worth remembering:** the service first threw Spring Security's `BadCredentialsException`, which matches no handler in `GlobalExceptionHandler` and so fell through to `@ExceptionHandler(Exception.class)` — a wrong client secret answered **500** and was logged at ERROR with a stack trace, making routine bad credentials look like a crash. This is the same trap the handler's own `AccessDeniedException` note describes: thrown inside the DispatcherServlet, it reaches the advice before `ExceptionTranslationFilter` can convert it. Any service throwing a Spring Security exception from inside a controller will hit this. Fixed with `InvalidClientCredentialsException extends BusinessException` (401, code `INVALID_CLIENT`, RFC 6749's `invalid_client`). Unknown client, wrong secret and disabled client answer **identically**, and the encoder runs against a dummy cost-12 hash when the client is unknown so timing does not reveal which ids are registered; `@Pattern` on `clientId` closes log injection before the service runs. `last_issued_at` is written by Hibernate dirty checking with no `save()` call, asserted in a test rather than assumed. New config: `ministore.auth.internal-audience` and `service-token-ttl`, in `application.yml`, **the test yml** (which replaces rather than merges, so an omission would have NPE'd on `now.plus(null)`), and `infra/.env` + `.env.example`. Seven tests in `ServiceTokenTest`; `SchemaSmokeTest` updated for three migrations and eight tables, its method names corrected because `allSevenTablesExist` used `contains` and would have kept passing while stating a false fact. `database-design.md` gains a `service_clients` section including the secret storage and rotation scheme, and `authentication.md` gains a subsection superseding its deferral note. **Stages 2 and 3 remain:** no resource server accepts `ministore-internal` yet — catalog, inventory and api-gateway validate `ministore-dashboard` only, proven by a test showing this service's own decoder rejects a token it just issued — so Stage 2 needs a dual-audience validator in `common`, and Stage 3 the renewing client in `cart-service`. TASK-197 is therefore not yet Done. | TASK-197, TASK-084, TASK-048, TASK-007, TASK-006 |
| 2026-10-25 | v7.7 | NEW TASK-198 — DEFECT, pre-existing since Phase 4 and unrelated to TASK-197, surfaced by chance while running the suite for it. `InternalSecurityTest.aTamperedSignatureIsRejected` fails about one run in four because it flips the last base64url character of the signature, which carries only 2 significant bits of a 256-byte signature (`256 mod 3 == 1`); `'A' -> 'B'` changes only the four bits that must be zero, so the signature decodes unchanged and the call returns 200. Given a fresh RSA pair per run, this has been a 25% failure rate **in CI on every push** since the test was written, and would have been diagnosed as a regression by whoever hit it next. Fixed by flipping the first signature character, whose six bits are all significant; verified both empirically (50,000 trials: the old helper was a no-op in 25.09% of cases, the new one in 0) and by four consecutive green suites — the deterministic proof being the one that counts, since four green runs would have been 32% likely even with the bug. Recorded as its own task rather than folded into TASK-197 because it shares no code with service tokens. The lesson generalises beyond this test: **truncating or perturbing the tail of a base64 value may be a no-op**, since trailing bits are padding — perturb a position whose bits are all significant. | TASK-198, TASK-046, TASK-043 |

| 2026-10-25 | v7.8 | TASK-197 Stage 2 complete — a service token is now accepted and its scopes enforced. `AnyAudienceValidator` in `common` (the module's **first** class under test, and its first tests at all) accepts a token whose `aud` matches any configured audience. Spring ships no such validator and both obvious constructions are wrong: `JwtAudienceValidator` takes a single audience, and `DelegatingOAuth2TokenValidator` is **AND**, so composing two audience validators rejects *every* token because none carries both. It drops null and blank audiences, so a service can pass an optional one unguarded, and **throws at construction** when nothing usable remains — a validator accepting nothing would otherwise reject every token at runtime, turning a config typo into unexplained blanket 401s. A plain class rather than a bean, because a bean in `common` would exist wherever `common` is on the classpath and collide with the `JwtDecoder` each service already defines. **Applied in `catalog-service` and `inventory-service` only — deliberately NOT in `api-gateway`.** No service-to-service call routes through the gateway: `customer-service` → `address-service` goes direct, and `cart-service` → `catalog-service` is direct gRPC, so a service token at the external ingress is never legitimate. `cart-service` and `customer-service` need no change at all — they verify with the customer key, so an internal-signed token fails their signature check before any claim is read. **Authorities now come from different claims for different token types:** `perms` for `typ: access` (the permissions table), `scope` for `typ: service` (the `service_clients` registry), nothing for anything else. Disjoint by construction and asserted in both directions — a service token carrying `perms` gains nothing from it, and an access token carrying `scope` gains nothing from that. **Scopes are enforced rather than decorative:** `ProductLookup.getVariants` requires `hasAuthority('product:read')`, where authentication alone previously sufficed. The real gain is default-closed: a gRPC method added to that server later is shut to every service instead of silently open. A dashboard access token does not satisfy it, which is intended. **New Spring Security 7 behaviour, recorded because it broke six tests before the cause was clear:** `JwtAuthenticationConverter` appends a `FactorGrantedAuthority` describing HOW the caller authenticated — `FACTOR_BEARER`, with `FACTOR_PASSWORD`, `FACTOR_WEBAUTHN`, `FACTOR_X509` and more in the same family — so the authority list is **never empty**, even for a token granted nothing. Harmless for `@PreAuthorize`, which asks whether one authority is present, but it breaks every assertion written as `containsExactly(...)` or `isEmpty()` under Spring Security 6. Any future test touching authorities will meet this. Also: catalog's `AbstractIntegrationTest` now **keeps** the generated private key instead of discarding it — no catalog test could previously sign a token, so nothing had ever exercised its decoder — and catalog's test `audience` was renamed from `ministore-internal-test` to `ministore-dashboard-test`, because the old value collided with Stage 1's service audience and a test asserting "the dashboard token is accepted" against a value reading "internal" would be actively misleading. No test referenced the old value. Tests: 9 new in `common`, 11 new in `catalog-service` (57 total there), inventory still 62. **Stage 3 remains:** the renewing client in `cart-service`, which is also the first end-to-end proof over the wire — these tests cover the two changed beans directly, not a gRPC call. | TASK-197, TASK-084, TASK-048, TASK-043 |
| 2026-10-26 | v7.9 | TASK-197 Stage 3 complete — `cart-service` can obtain and present its own service token, which closes the mechanism. `ServiceTokenClient` caches the token and renews a minute before expiry; **lazy rather than scheduled**, so there is no background thread to manage or reason about at shutdown, at the cost of the first call after an expiry paying issuance latency — once per ten minutes. The read path is lock-free (volatile check and return); only renewal synchronises, with a re-read inside the lock so a burst of concurrent renders yields one issuance request, not a burst. The token is attached by spring-grpc's own `BearerTokenAuthenticationInterceptor`, so **no interceptor was written**; constructing it with a `TokenSupplier` rather than a token is what removes the need for a scheduler, because the supplier is consulted per call. A token captured once at startup would work for ten minutes and then fail permanently. **Two API facts that cost a build each, both found by inspecting the jar rather than guessing a second time:** `BearerTokenAuthenticationInterceptor` has overloads taking `Supplier<String>` and `TokenSupplier`, and since `TokenSupplier.token()` has the same shape as `Supplier.get()` — no arguments, returning String — a bare method reference matches both and the call is **ambiguous**; the argument needs a declared type. And spring-grpc's channel property is **`target`, not `address`**, with the scheme mandatory: its own default is `static://localhost:9090`. **Failure handling:** every dependency failure becomes **503** via `UpstreamUnavailableException extends BusinessException`, never a stale or partial answer — a cart shown with stale prices is worse than one that fails, because `order-service` snapshots price at checkout so a stale display price differs from the charge. A gRPC `StatusRuntimeException` is translated rather than allowed to escape, which would otherwise reach the `Exception` catch-all as a 500, the identical trap Stage 1 hit with `BadCredentialsException`. `UNAUTHENTICATED` and `PERMISSION_DENIED` are logged as operator errors since no retry fixes a wrong secret, but the shopper learns only that a dependency is unavailable. **The proto is duplicated, deliberately:** `cart-service` holds a byte-identical copy, generating stubs into `com.ministore.catalog.grpc` because the package names the contract's owner and not the generating module. A shared module is the better design and is now **TASK-199**; doing it here meant refactoring catalog and inventory inside a cart task. Copied with `cp` rather than transcribed, because a wire contract is exactly where a silent transcription drift would be worst. **Proof is in two halves, and TASK-197's expected result is NOT literally met:** `cart-service` has no endpoint that triggers a cart render until TASK-084, so no single run makes the end-to-end call. Seven in-process gRPC tests — cart-service's **first tests** — show the token arriving as a Bearer credential, reused while fresh, renewed inside the window (asserting the *renewed* value is the one used, since a cache that re-fetched and kept the stale value would pass a weaker assertion), and every failure becoming 503. Live checks against running `internal-identity` and `catalog` show the real token accepted, a missing token refused with `UNAUTHENTICATED`, and a service token with **zero scopes** refused with `PERMISSION_DENIED` — that last one via a temporary `scope-probe` registry row, inserted and deleted in one transaction-scoped script, and it is the one that matters: without it a successful call was equally consistent with `@PreAuthorize` doing nothing. Those live results are recorded here rather than encoded as a test, because a live-stack test cannot run in CI and would rot. **`ProductLookupClient` has no caller and is dead code until TASK-084 wires it into the cart render.** | TASK-197, TASK-199, TASK-084, TASK-048 |
| 2026-10-26 | v8.0 | CLARIFICATION to TASK-084, before implementation. Its description conflicts with `database-design.md` in five places, and the conflicts are resolved in the document's favour because the document is the schema of record and was written after the task list. **(1) "a price snapshot" is wrong and is dropped.** `database-design.md` states "The cart stores `variant_id` and `quantity` only — never price", with the reason: "A price copied into the cart would go stale silently, and the customer would see one number and be charged another." The snapshot idea is not wrong, it is misplaced — `order_items` snapshots sku, product name, variant name, unit code and unit price at checkout, which is why `product_lookup.proto` carries every one of those fields. Cart does not. The second half of TASK-084's own sentence, "the authoritative price is re-checked at checkout", is consistent with the design and stands. **(2) "product id" means `variant_id`.** Not cosmetic: a product has many variants, so a line keyed by product id cannot say which was chosen, and the Redis field layout is literally `item:{variantId}`. **(3) "implement `carts` and `cart_items`" does not mean two tables.** Both are represented by a single Redis Hash per cart — the key is the cart, each `item:` field is a cart item — because "splitting them into two Redis structures would buy nothing and cost a round-trip". `database-design.md` already reconciles this; recorded so the task is not read as requiring two structures. **(4) The description omits the currency rule, which is mandatory and is the specific reason this task was blocked on TASK-197.** A cart holds exactly one currency, set by the first item added; adding a variant priced in a different currency is refused with a conflict. Only `catalog-service` knows a variant's currency, so the add-item path must call `ProductLookup` over gRPC — see Change Log v7.5. This is the whole reason multi-currency works with no `exchange_rates` table and no conversion: PayPal charges one currency per transaction, so a mixed cart could never become one payment. **(5) Guest carts are out of scope here.** The key layout defines `cart:guest:{guestToken}` alongside `cart:customer:{customerId}`, but TASK-086 owns guest carts and the merge rule, so TASK-084 implements the customer key only. **DECISION on the expected result's "totals recompute after each change":** it means **quantity** totals, not money. TASK-084 returns `variant_id`, quantity, the cart's currency and a line count / total quantity; TASK-085 adds price, name, image and the money total, since it already owns "current price via gRPC to catalog". Rationale: TASK-084's gRPC call exists only to validate currency on **write**, so a GET cart must not fail when `catalog-service` is unreachable. Coupling the read path to catalog is TASK-085's job and belongs with TASK-085's own decision about how to degrade — introducing it here would make it an accident rather than a choice. Also note TASK-084's status is now unblocked: TASK-197 completed on 2026-10-26 (v7.9), and `ProductLookupClient` in `cart-service` is the client this task consumes — for currency only, with display enrichment arriving in TASK-085. | TASK-084, TASK-085, TASK-086, TASK-197, TASK-006 |
| 2026-10-26 | v8.1 | TASK-084 implemented per the v8.0 CLARIFICATION: one Redis Hash per cart, `variant_id` not product id, no price stored, currency enforced on write, quantity totals only, customer carts only. `CartRedisRepository` wraps `StringRedisTemplate` with `HGETALL` / `HINCRBY` / `HSET` / `HDEL` / `DEL` and re-applies `EXPIRE` on every write; `touch()` is private and called from write paths alone, so a read cannot extend an abandoned cart's life — **both halves are tested**, and the pair is what to re-check if that class changes. Ownership is by construction: no cart id appears in any path, so a shopper cannot name another's cart, and the key comes from the authenticated `sub` alone. **Three API behaviours decided and now documented in `database-design.md`:** adding a variant already present **sums** the quantity (two presses mean two; `HSET` would silently discard the first), `PATCH` with quantity `0` is a **400** rather than a silent removal (`DELETE` exists for that), and totals are **quantity, not money**. The add rule and TASK-086's merge rule differ deliberately — adding sums, merging takes MAX. **A trade-off worth knowing:** add is `HINCRBY`, so the per-line ceiling is checked *after* the increment and clamped back, meaning a rejected add leaves the line at the ceiling rather than untouched. Chosen over read-then-write, which loses one of two concurrent adds from the same shopper on two tabs and loses it silently; doing it properly needs Lua or `WATCH`. **Two slips, both caught by the build and both worth remembering:** `List.getFirst()` is Java 21 (`SequencedCollection`) and this project targets 17 — the same class of error as the earlier `case null ->` attempt; and a TTL asserted with `getExpire(key, TimeUnit.DAYS)` read **89** rather than 90, because `P90D` is 7,776,000 seconds, a second elapses before the read, and 7,775,999 / 86,400 truncates. The TTL was right and the assertion was wrong — **any unit coarser than the elapsed time reads one short**. `AuthenticationRequiredException` is a `BusinessException` (401, `AUTHENTICATION_REQUIRED`) thrown by the service, not enforced by `SecurityConfig`, because `/api/v1/cart/**` is deliberately `permitAll` for the guest carts TASK-086 adds — Spring cannot reject an anonymous request there, so until TASK-086 a cart call without a customer is an error rather than anonymity. Tests: 15 in `CartApiTest` against **real Redis** via Testcontainers, plus Postgres started only so the datasource and JPA autoconfiguration can form a context (TASK-084 writes no tables). `ProductLookupClient` is replaced with **`@MockitoBean` — the project's first use** — since its gRPC path is already covered by `ServiceTokenFlowTest` and what matters here is how cart reacts to an answer. cart-service total is now 22. **Known gap, recorded not fixed:** `CartApiTest` authenticates with the `jwt()` post-processor, which bypasses the `JwtDecoder` entirely, so nothing verifies cart-service rejects a customer token with the wrong audience, issuer or signature. That is a TASK-082 gap, but cart-service is now the only service whose decoder has no test, and TASK-088 is the natural place to close it. | TASK-084, TASK-085, TASK-086, TASK-088, TASK-082, TASK-006 |
| 2026-10-26 | v8.2 | TASK-199 done, pulled forward ahead of TASK-085 because its own stated trigger had fired: TASK-085 needs `stock_check.proto` in `cart-service`, which would have taken the repository from two proto copies to four. New `services/contracts` module holds every `.proto` and generates once; `catalog-service`, `inventory-service` and `cart-service` depend on it and no longer configure `protobuf-maven-plugin`. `contracts` declares `protobuf-java`, `grpc-stub` and `grpc-protobuf` at **compile** scope — read off the generated sources rather than guessed, and `grpc-api` arrives transitively through `grpc-stub` — so consumers inherit what their own generated code needs. Listed first in the parent `<modules>`, and the `spring-boot-maven-plugin` is deliberately absent: a library jar repackaged as an executable archive is one nothing runs. The gRPC **starters** stay in each service (`-grpc-server` in catalog and inventory, `-grpc-client` plus `grpc-inprocess` in cart); those are the Spring and test integrations, separate from code generation. **Three things found along the way, each of which will catch someone again. (1) The `<executions>` block in all three service poms was dead.** It contained an empty `<goals>`, which binds nothing — the plugin's own default binding is what runs generation, under execution id `generate` rather than the `default` an id-less execution would receive. `contracts` omits the block entirely and generation is unaffected, which is the proof. The exact mechanism by which the plugin self-binds is **not established** and is deliberately not guessed at here. **(2) The plugin caches by digest under `target/protobuf-maven-plugin/`.** Deleting `target/generated-sources` alone makes it skip as up-to-date and emit **nothing**, which during a proto move is indistinguishable from having broken the move. Clear both, or run `clean`. **(3) Git attributed the rename to cart's copy, not catalog's original**, because the two files were byte-identical and rename detection picked arbitrarily — the duplication having one last effect on its way out. Harmless, but `git log --follow` on `contracts/src/main/proto/product_lookup.proto` now traces to its TASK-197 Stage 3 copy rather than to TASK-069 where the contract was written. **Verification was deliberately not just a green build.** A compile proves the stubs compile, not that they are wire-identical. `clean install` plus the full reactor gives **191 tests** across six modules, all green — itself a correction, since earlier totals in this log omitted `customer-auth-service`'s 10. On top of that, catalog's startup log shows `Registered gRPC service: ministore.catalog.v1.ProductLookup`, proving the descriptor resolves at runtime from the jar, and the live gRPC checks returned **byte-identical results** to those recorded in v7.9: a real service token accepted with the same `missing_variant_ids` echo, and a missing token refused with `UNAUTHENTICATED`. One unexplained incident, recorded rather than dressed up: catalog's first start after the refactor never bound 8094 and sat alive for several minutes; the same code then started in 9.9 seconds on a plain restart, so it was not the move, and no cause was established. **Also, unrelated and normally its own commit:** three pre-existing Status lines sat at four spaces instead of two — TASK-058, TASK-066 and TASK-068, finished between 29 September and 9 October — each rendering as a sub-bullet of "Expected result" rather than a sibling. Included here because the checker that found them was written while verifying this task; that drift had been accumulating since Phase 6 and was invisible until something looked for it. | TASK-199, TASK-085, TASK-197, TASK-069, TASK-073, TASK-058, TASK-066, TASK-068 |
| 2026-10-26 | v8.3 | TASK-085 done. The cart read path now enriches every line from catalog and annotates it from inventory. **The contract gained two fields:** `VariantDetail.image_url = 11` and `image_alt = 12`, appended so the change is wire-compatible in both directions — TASK-069 defined the proto without an image even though TASK-085's own description requires one, which was an unstated requirement rather than a contradiction. Thanks to TASK-199 that was a one-place edit. **Image selection has a trap in it:** the variant's own lowest `display_order` image wins, falling back to the product's primary. `product_images.variant_id` is nullable so an image is either variant-specific or product-level, and `is_primary` is unique per **PRODUCT** — so a variant image is never flagged primary, and an implementation filtering on `is_primary` would silently ignore every variant image and show the product shot on every line. `ProductLookupTest` covers exactly that: a variant image with `is_primary` false beating a product primary with it true. catalog's lookup now runs **four** batch queries rather than two (variants, products, variant images, product primaries) — still constant in cart size, which is the property that matters, but double the round trips on a hot path; it collapses to one join if that ever shows up. **The degradation asymmetry is the new idea here:** catalog unreachable is a 503 because a cart without prices is unusable and `order-service` snapshots price at checkout, so a stale price means charging a different number; inventory unreachable serves the cart with `availabilityKnown: false` and per-line `available`/`sufficient` as JSON null, because the warning is advisory and stock is enforced at checkout. Null means "could not ask", never "none in stock". **A defect found by the tests and worth remembering:** `StockCheckClient` caught only `StatusRuntimeException`, which is not enough — the token is fetched INSIDE `BearerTokenAuthenticationInterceptor`, so a `ServiceTokenClient` failure arrives as `UpstreamUnavailableException` and escaped the catch, turning the advisory check into a 503 and defeating the entire class. In production it was masked because `ProductLookupClient` needs the same token and fails first, where a 503 is correct — a guarantee holding only through call ordering is not a guarantee. Any degrading client must catch what its interceptors throw, not only what the RPC throws. Found only because the test config points `service-token.base-url` at an unreachable port. **Also closes inventory's default-open gRPC:** `@PreAuthorize("hasAuthority('inventory:read')")` on `checkAvailability`, with `inventory:read` added to cart-service's registry row — `inventory:read` is a seeded permission ("View stock levels"), so the scope names the string the permissions table already uses. `StockCheckGrpcService` had **no test at all**; it now has 7, including the negative case, because a passing call alone is equally consistent with the check doing nothing. `ProductLookupGrpcService` likewise had none and now has 9. **Observable changes beyond the new fields:** `lineCount` is now the number of rendered lines and excludes variants unknown to catalog, which are surfaced in `unknownVariantIds` rather than dropped — `database-design.md` requires that the caller be told which lines to drop, and silently vanishing items would be worse. Money is a decimal STRING at scale 4, matching the proto and the Kafka payloads, because a JSON number is a double in most clients. A blank price from catalog throws rather than being read as zero: showing a fabricated total is the harm the never-price rule exists to prevent. Every mutation now also enriches, so add/update/remove each make two gRPC calls, and add makes three — deliberate, since the client wants the whole cart back. The TASK-084 test asserting money's absence was **inverted** rather than deleted, because that absence was a decision and its reversal should be equally visible. Tests: catalog 66, inventory 69, cart 28, **213 across six modules** after a clean reactor build. One process failure worth noting: `StockCheckTest.java` was committed to disk as **0 bytes** and the build passed green with the test simply not existing — the eighth empty file in this project, caught only because inventory's total did not move. `find services -name '*.java' -size 0` now runs before the test command rather than only in the pre-commit checks. | TASK-085, TASK-084, TASK-086, TASK-088, TASK-069, TASK-073, TASK-199, TASK-197 |
| 2026-10-26 | v8.4 | CLARIFICATION to TASK-086, before implementation. Three points, two of which change what the task does. **(1) The merge cannot be event-driven, despite "merge on login".** The login happens in `customer-auth-service`, which knows nothing about a guest cart token, so a `CustomerLoggedIn` event would carry no way to find the cart to merge. The client is the only party holding both credentials at the same moment, so the merge must be client-triggered. DECISION: an explicit `POST /api/v1/cart/merge`, authenticated, taking the guest token. One obvious moment, idempotent, and a failure is visible and retryable rather than hidden inside an unrelated response — the alternative, merging as a side effect of the first authenticated request, buries a partial failure in a GET and puts merge logic on every cart call. **(2) The guest token travels in a header, not a cookie.** `database-design.md` says "token in an HTTP-only cookie". DECISION: a custom `X-Cart-Token` header, minted by `cart-service` on the first guest write and returned to the client, which stores and resends it. Reasons: the project has **zero cookie code** — `authentication.md` documents the refresh token as `HttpOnly; Secure; SameSite=Strict` and its sequence diagram shows `customer-auth-service` setting it, but `LoginResponse` returns `refreshToken` in the body and nothing anywhere calls `ResponseCookie` or `addCookie`, so there is no precedent to follow; a cookie needs CORS credentials configured end to end and makes Postman testing awkward; and it sits oddly beside the storefront holding its access token in memory rather than in a cookie. The token is **server-minted and opaque** rather than client-chosen, so one client cannot guess or collide with another's cart namespace. **(3) A bug this exposes.** `CartRedisRepository.touch()` hardcodes `properties.customerTtl()`, so the moment guest keys exist a guest cart would receive the 90-day customer TTL instead of 30 — `guestTtl` has been configured but unused since TASK-084 and would have stayed unused while appearing wired. TTL is now selected from the key prefix, keeping the choice in the one place that applies it. **Also noted, not fixed here:** `authentication.md`'s refresh-token cookie is documented but unimplemented — TASK-039 is marked Done and returns the refresh token in the response body. That is a real gap between the document and the code, unrelated to carts, and it wants its own task rather than being folded into a cart change. | TASK-086, TASK-084, TASK-039, TASK-006 |
| 2026-10-27 | v8.5 | TASK-086 done, per the v8.4 CLARIFICATION: guest carts keyed by a server-minted `X-Cart-Token`, merged by an explicit client-triggered `POST /api/v1/cart/merge`. **`CartIdentity` and `CartIdentityResolver` put the "whose cart is this?" question in one place.** An authenticated customer always wins and a presented guest token is **ignored** rather than merged implicitly — merging as a side effect of a GET would hide a partial failure inside an unrelated response. Minting happens on **writes only**: a read by a tokenless guest returns an empty cart and no token, because minting on a GET would hand one to every crawler, each creating a Redis key that then sits for its full 30-day TTL. `forRead` returns `Optional.empty()` so "a guest with no token" is representable, which is what lets a GET answer without touching Redis at all. The token is 32 random bytes as 43 base64url characters — server-minted and opaque, because a client-chosen key would let one client guess or collide with another's namespace. **The bug v8.4 predicted, now fixed:** `CartRedisRepository.touch()` hardcoded `customerTtl()`, so the moment guest keys existed a guest cart would have received 90 days instead of 30 while `guestTtl` stayed unused but appeared configured. TTL is now selected from the key prefix, and a test asserts 30 days on a guest key — without it that bug could silently return at any later refactor. **The merge takes MAX, not the sum**, deliberately opposite to the add path: two presses of "add to cart" are two intentions; two stored records of one intention are not. It is idempotent by construction because the guest key is deleted **last**, so a failure mid-merge leaves the guest cart intact and retryable — the reverse order could lose a cart. Not atomic across the two keys, accepted for a once-per-login operation where retry is already safe. **A currency conflict is refused with 409 `CURRENCY_MISMATCH`**, writing nothing and leaving the guest cart in place so the client can offer a choice. Merging into a mixed cart would breach "a cart holds exactly one currency" by the back door, and PayPal charges one currency per transaction so the result could never become a single payment. The guard lives in `CartService`; `CartRedisRepository.merge` stays mechanical and performs no policy. **`database-design.md` corrected in two places where it now contradicted the code** — the key layout said "HTTP-only cookie" and the merge was described as happening on login. A reader trusting it would have built a client that sets a cookie and expects the merge to happen by itself. **Observable changes:** a tokenless call is now an empty cart rather than 401, so TASK-084's `AuthenticationRequiredException` survives only on the merge endpoint, and the test asserting the 401 was **inverted** rather than deleted because that behaviour was a decision whose removal should be as visible as its introduction. `add`, `updateQuantity` and `remove` now return `CartIdentity` and the controller re-reads for the body, so a mutation costs an extra enrichment pass — `add` makes three gRPC calls where TASK-084's made one. The minted token is returned **once**, on the request that created it; echoing it on every response would be noise the client must learn to ignore and would leak a guest's token into logs far more often than necessary. The guest token travels in the merge **body** rather than the header, because on every other endpoint that header means "this is my cart" while here it names a different one — same header, opposite meaning, is how a client merges a cart into itself. **A guest cart is unreachable if the client loses its token**, by design, since the token is the identity; the sliding 30-day TTL is what reclaims it and no sweep exists or is needed. Tests: 30 in `CartApiTest` (+9), cart-service 37, **222 across six modules** after a clean reactor build. **Also: the ninth 0-byte file**, `MergeRequest.java` — but the first to announce itself, because something imported it and javac said "file does not contain class". The previous eight were silent precisely because nothing referenced them, which is backwards from what you would want: an empty file only complains when it is depended upon. | TASK-086, TASK-084, TASK-085, TASK-087, TASK-088, TASK-039, TASK-006 |
| 2026-10-27 | v8.6 | TASK-087 done — wishlists, and **cart-service's first PostgreSQL anything.** Its datasource, JPA and Flyway had been configured and idle since TASK-082, with `classpath:db/migration` not existing; Flyway logged "No migrations found. Are your locations set up correctly?" and tolerated it only because `failOnMissingLocations` defaults to false. `V1__create_wishlists.sql` ends that. Both tables carry a **real** foreign key with ON DELETE CASCADE, because both live in cart-service's own database — only `customer_id` and `variant_id` go without, since those rows belong to other services. `wishlist_items` uses `@IdClass` with a plain Serializable key class and two `@Id` fields on the entity, following `InventoryId`'s precedent rather than inventing a mapping. **Two decisions, the first of which TASK-087 explicitly asked to be documented. (1) A duplicate save is a no-op, not a 409.** A wishlist is a SET: "save this" asserted twice is the same assertion — deliberately unlike the cart's add, which sums, because two presses of "add to cart" are two intentions while two presses of a heart icon are one. The composite primary key already makes the duplicate impossible; the API stops caring. **(2) One implicit `My Wishlist` per customer, with no wishlist CRUD.** The `name` column and `UNIQUE (customer_id, name)` are built anyway so named lists need new endpoints rather than a migration, but nothing asked for them and the storefront has one wishlist page, so they would have shipped with no caller. There is **no guest wishlist**: `customer_id` is NOT NULL and saving for later is meaningless without somewhere for later to find it, so `/api/v1/wishlist/**` falls under `anyRequest().authenticated()` while `/api/v1/cart/**` stays `permitAll` — the two produce differently-shaped 401s, Spring's bare one versus the cart's coded `ErrorResponse`, which a test now pins. **Move-to-cart is the only operation in the system spanning two engines, and its ordering is the design:** it writes to Redis and then deletes from PostgreSQL, so a failure leaves the item still saved and retryable; the reverse could delete it and then fail to add it, losing it entirely — the same reasoning that makes the guest-cart merge delete its source key last. **There is no transaction across the two engines and cannot be.** `@Transactional` covers the JPA side only, which is why the Redis write is outside it. If the delete fails after the cart write succeeds the item is in the cart AND still in the wishlist — duplicated rather than lost, the direction worth failing in. It delegates to `CartService.add`, so the currency rule and the purchasable check come free rather than being reimplemented. **Observable details:** `itemCount` counts rendered lines and so excludes variants catalog no longer knows, which are surfaced in `unknownVariantIds` exactly as the cart does; a variant archived after saving stays visible with `purchasable: false`, because a shopper should be told what they saved is unavailable rather than watch it vanish; a read never creates a wishlist row, so an empty wishlist returns a null id; and `move-to-cart` takes an **optional** body, so a bare POST moves one and `{"quantity": 3}` moves three. `AbstractIntegrationTest` now resets **both** datastores — Redis cart keys and the two PostgreSQL tables — where it previously cleared only Redis, because wishlists are the first rows cart-service persists. **Carried forward, not fixed:** `carts.add(null, ...)` is now the second site passing null to mean "I am authenticated, resolve me from the context", after `CartController.respond`. Two occurrences is where an overload taking `CartIdentity` starts to earn its keep; left alone rather than refactored mid-task. **A test-fixture hazard that bit twice:** `given(catalog.getVariants(any()))` re-stubbed to name only the newest variant makes every earlier one look unknown to catalog, and the symptom is always a count one short — it caused `aSecondCurrencyIsRefused` in TASK-085 and `savingTwiceReusesTheSameWishlistRatherThanCreatingASecond` here. Any test saving two things must stub both; `catalogReturnsBoth` exists in both test classes for that. Tests: 15 in `WishlistApiTest`, cart-service **52**, **237 across six modules** after a clean reactor build. | TASK-087, TASK-084, TASK-085, TASK-086, TASK-088, TASK-082, TASK-006 |
| 2026-10-27 | v8.7 | CLARIFICATION to TASK-088, before implementation. **Its description and its dependency list disagree about scope.** The description names "unit tests for cart arithmetic and merge rules, integration tests for cart and wishlist endpoints, and contract tests for the gRPC calls to catalog and inventory" — all cart-service, catalog and inventory. But its dependencies include **TASK-079, TASK-080 and TASK-081, which are all customer-service**, and a test-suite task that depends on "Customer profile schema and APIs" while testing nothing in customer-service would be incoherent. DECISION: the dependency list governs, so **TASK-088 covers customer-service as well.** **The reason that matters: `customer-service` has no `src/test` directory at all.** 24 main classes, zero tests, and only `spring-boot-starter-test` in its pom — no Testcontainers, no `spring-boot-webmvc-test`, no `spring-boot-security-test` — so the scaffolding does not exist either. It was built across TASK-079, TASK-080, TASK-081 and TASK-056 with nothing verifying any of it, and it is the service that enforces customer data ownership. Specifically unverified: `CustomerProfileService.requireOwnership` throws **403 before the lookup**, so a random UUID returns 403 rather than confirming non-existence; `CustomerAddressService`'s three default-flag rules — the first address becomes default regardless of the request, `isDefault:false` on the current default is ignored, and **deleting the default promotes another** (the defect TASK-064 hit with primary images); `HIERARCHY_MISMATCH` when the client's province contradicts the resolved ward; a foreign address id returning **404 not 403**, because the path holds someone else's id and 404 refuses to confirm existence; `AddressHierarchyClient` mapping address-service's 404 to a **400**, since the ward the customer sent is the thing that is wrong; `CustomerEventListener` creating a profile from `CustomerRegistered`; and customer-service's own `JwtDecoder`. **An audit of what the description asks for, so TASK-088 does not re-cover ground.** Already present: cart arithmetic and merge rules (six tests — quantity summing, the zero rejection, MAX on merge, variants the customer cart lacked, idempotent re-merge, the currency refusal); cart and wishlist endpoints (`CartApiTest` 30, `WishlistApiTest` 15); and both gRPC servers tested directly (`ProductLookupTest` 9, `StockCheckTest` 7) with the client tested against an in-process fake (`ServiceTokenFlowTest` 7). **Genuinely missing, and therefore TASK-088's actual work:** (1) customer-service's entire suite, including its scaffolding; (2) **cart-service's `JwtDecoder`, the only untested decoder in the project** — `CartApiTest` authenticates with the `jwt()` post-processor, which bypasses decoding entirely, so nothing verifies cart rejects a customer token with the wrong audience, issuer or signature (recorded in v8.1); (3) a **contract** test in the sense the description means — what exists tests each side separately, and nothing would catch the two drifting apart, which TASK-199's single proto makes structurally unlikely but "unlikely by construction" is not the same claim as "tested"; (4) **TASK-085's live wire verification**, outstanding since v8.3 and now behind three tasks of changes, which TASK-088 is the natural home for since it is explicitly about verification and the stack must come up anyway. **Note on TASK-056:** the customer address book is not in TASK-088's dependency list, because TASK-056 belongs to Phase 5 — but it lives in customer-service and is equally untested, so its rules are covered here rather than left stranded between phases. **TASK-053 does not block this:** address tests mock `AddressHierarchyClient` rather than calling a live address-service, so the missing Vietnamese administrative dataset is irrelevant to them. | TASK-088, TASK-079, TASK-080, TASK-081, TASK-056, TASK-085, TASK-082, TASK-199 |
| 2026-10-28 | v8.8 | TASK-088 done, per the v8.7 CLARIFICATION that its dependency list governs rather than its description — so it covered customer-service, which had **no `src/test` directory at all**. 24 classes, zero tests, built across TASK-079, TASK-080, TASK-081 and TASK-056, in the service that enforces customer data ownership. It now has **45**. **The assertion that most needed to exist:** `aForeignIdThatExistsNowhereIsStillForbiddenNotNotFound` pins the *order* of the ownership check. `requireOwnership` runs before `load`, so an id that exists nowhere is still 403 — if those two ever swapped, the endpoint would become an existence oracle for any UUID, and nothing else in the project would notice. Also pinned: a foreign profile is 403 while a foreign ADDRESS is 404, which is deliberate and opposite — in TASK-080 the path holds the caller's own customer id, which they plainly know, so 403 leaks nothing; in TASK-056 it holds an address id that may be someone else's, and 404 refuses to confirm existence. **The three address default-flag rules are now proven rather than merely intended**, including `deletingTheDefaultPromotesAnotherAddress` — TASK-064 shipped exactly that bug for product images, where removing the primary left zero primaries, and the address version avoided it only because the code was written carefully. `defaultCount` is asserted in SQL rather than through the API, because the invariant belongs to the partial unique index: zero or one, never two. **The Kafka consumer's guards are covered**, each of which exists because a throw escaping a listener is retried ten times and then dropped (v6.8). `aRedeliveryWithDifferentFieldsDoesNotOverwriteTheExistingProfile` is the one that matters most: it proves `createIfAbsent` really is ON CONFLICT DO NOTHING, so a replayed old message cannot undo a newer profile — a data-safety claim that rested on a comment until now. The no-`eventType` test was checked against the log to confirm it exercises the **null guard** and not the parse guard, since both skip and both would satisfy the assertion. **Every decoder in the project now has a test.** cart-service was the last — the gap v8.1 recorded — and it mattered most there, because `/api/v1/cart/**` is permitAll for guest carts, which makes the decoder the only thing between an anonymous request and an authenticated one. In both new decoder tests the strongest assertion is `aTokenSignedByAnotherKeyIsRejected`, which mints with a freshly generated foreign pair and so proves the two account domains are separated **cryptographically** rather than by an audience check someone could delete — the claim `authentication.md` has made since TASK-007, unverified on the customer side until now. Honest limit: `theServiceAudienceIsRejected` signs with the customer key, so it would fail at the signature too; it proves *something* refuses a service audience, not specifically the audience validator. **The contract test is a descriptor assertion in `contracts`** — the module's first tests — asserting field NUMBER → TYPE and repeated-ness for all seven messages plus both service paths. Deliberately a change detector, which is normally a smell and here is the point: TASK-199's single proto means two services can never disagree with *each other*, but nothing stopped the proto itself being edited incompatibly. Change field 8 from string to int32 and both sides regenerate happily and fail on the wire. **Field names are deliberately NOT asserted** — the wire carries numbers, so renaming is a source question, not a contract break. The exact field count IS asserted, so adding a field fails until it is listed; `image_url = 11` would have landed here first. Rejected alternative: a client-against-real-server test would need cart-service to take a test dependency on catalog-service, coupling two services' builds, and would drag in catalog's whole Spring context. **TASK-085's live wire verification is finally closed**, carried since v8.3 through three tasks. Six checks across both servers: a token carrying `{product:read, inventory:read}` succeeds on each; no token is UNAUTHENTICATED on each; a **zero-scope** token is PERMISSION_DENIED on each. Without that last pair, success was equally consistent with `@PreAuthorize` doing nothing — and inventory's enforcement had never been exercised over a connection at all, existing only as an annotation and a `@WithMockUser` test. Run via a temporary `scope-probe` registry row, inserted and deleted with the delete in a `finally`; cart-service's row was never touched and the table was verified unchanged afterwards. Stated limit: catalog returned `missing_variant_ids` because no such variant exists in the local database, so **`image_url` was never populated in a live response** — the wire and the authorization are proven live, the image selection by `ProductLookupTest`'s nine tests against real Postgres. Calling the whole thing end-to-end would overstate it. **Reactor: 298 tests across eight modules** after a clean build, from 237. `MiniStore Customer Service` now takes 1:15 where it took under two seconds, because it had nothing to run. **Two modules still have no tests at all: `api-gateway` and `address-service`.** Neither is in TASK-088's dependency list so both were out of scope, but they are now the only untested modules and that should not be discovered by accident. address-service is partly explained by TASK-053 — its hierarchy tables are empty, so most of its behaviour has nothing to act on. **Also found incidentally:** `CustomerAddressController` returns **201** on create while `CartController` and `WishlistController` return **200**. Neither is wrong — a cart add mutates an existing collection rather than creating an addressable resource — but the inconsistency is undocumented and cost two failing assertions to discover. | TASK-088, TASK-079, TASK-080, TASK-081, TASK-056, TASK-085, TASK-199, TASK-064 |
| 2026-10-28 | v8.9 | DECISION for TASK-089, recorded before the skeleton because it shapes five later tasks and is expensive to undo. **`order-service` is the first service to serve BOTH account domains.** TASK-094 (list-my-orders) and TASK-095 (tracking) are customer-facing; TASK-096 (search across customers, change status) is dashboard-facing and "guarded by a permission". Every service built so far is single-domain — catalog, inventory and internal-identity validate internal tokens only; customer-service and cart-service validate customer tokens only; and `api-gateway` has just `internalJwtDecoder`, so customer routes pass through it unvalidated and are checked downstream. DECISION: **two named `JwtDecoder` beans and two `SecurityFilterChain` beans, split by path.** `/api/v1/orders/**` validates customer tokens with ownership as the authorization model, as TASK-080 and TASK-084 do; `/api/v1/internal/orders/**` validates internal tokens with `@PreAuthorize` on `order:read` and `order:update`, which are already seeded permissions. **The rejected alternative is worth recording because it looks attractive and cannot work:** reusing `AnyAudienceValidator` from TASK-197 Stage 2 so one chain accepts either audience. The two domains have **different signing key pairs** — `authentication.md`'s central decision, "the separation is enforced by cryptography rather than by remembering to write an `if`" — so a single `NimbusJwtDecoder` built `withPublicKey` cannot verify both. Making it work would need a key-resolving decoder, which would dissolve exactly the guarantee the separate keys exist to provide: today a customer token presented at an internal path fails at the **signature**, before any claim is read. Two chains keep that true. Also rejected: deferring the internal chain to TASK-096, on the TASK-197 precedent of waiting for a consumer. Declined here because TASK-096 would then have to restructure `SecurityConfig` rather than add to it, and the path split is far easier to get right before five tasks assume a single shape. **Port 8098**, the next free one after cart's 8097. `ORDER_DB_PASSWORD` already exists in `infra/.env.example` from TASK-006's planning; `ORDER_DB_URL`, `ORDER_DB_USER`, `ORDER_PORT` and `ORDER_URI` are new. `order-service` is currently an empty directory with a `.gitkeep` and is commented out at line 39 of the parent pom, like `payment-service` and `notification-service`. | TASK-089, TASK-094, TASK-095, TASK-096, TASK-007, TASK-197, TASK-199 |
| 2026-10-28 | v9.0 | TASK-089 done — `order-service` starts and reports healthy on **8098**, built per the v8.9 DECISION with **two decoders and two filter chains**, the project's first service serving both account domains. `/api/v1/internal/orders/**` is matched by chain 1 and validates internal tokens with the `perms`/`scope` converter catalog and inventory use; everything else falls to chain 2, which validates customer tokens with no converter at all, because a customer token carries no roles and no permissions and is authorized by ownership. The internal decoder accepts the **service** audience as well as the dashboard's, since TASK-097's saga participants hold service tokens rather than a human's. **The ordering is load-bearing:** Spring tries each chain's `securityMatcher` in `@Order` sequence and the first match wins, so the narrower internal path must come first — otherwise chain 2 would need a negative matcher excluding the internal prefix, which is exactly the kind of rule that quietly stops matching when someone adds a route. **Evidence the matcher actually scopes, rather than chain 1 swallowing everything:** `/actuator/**` is `permitAll` on the **customer** chain only, and the internal chain's matcher does not cover it — so `/actuator/health` returning 200 proves chain 1 is bounded. Spring also raised no unreachable-filter-chain error at startup. **Stated gap:** both order paths return 401 without a token, which any configuration produces and therefore proves nothing about the split. That a token valid for ONE chain is rejected by the other is still unverified — it needs internal-identity running, and it will be far better evidence in TASK-094/096 when real endpoints make the distinction observable as 404-versus-401 rather than 401-versus-401. Four matching 401s were not allowed to stand in for that. **`ministore_order` and `order_user` already existed** — `infra/postgres/init/01-create-databases.sh` has carried all nine databases since the volume was first created, so there was no provisioning step. Only `ORDER_DB_PASSWORD` was already in `.env`; `ORDER_DB_URL`, `ORDER_DB_USER`, `ORDER_PORT` and `ORDER_URI` are new, and none is a secret. **The skeleton deliberately omits what later tasks need:** no `contracts` or `spring-boot-starter-grpc-client` until TASK-091 calls catalog and inventory, no `spring-boot-starter-kafka` until TASK-092's outbox, no `spring-boot-starter-restclient` until the address check. cart-service grew exactly that way, and a skeleton pre-declaring five unused dependencies is not a skeleton. Flyway runs with no migrations until TASK-090 and logs "No migrations found", which `failOnMissingLocations` defaulting to false tolerates — the state cart-service sat in between TASK-082 and TASK-087. **A defect found in `run.sh`, pre-existing and unrelated:** its usage block listed **five of nine** services, having drifted since Phase 6 because each service's task added a `case` entry and never the help text. Completing it exposed a worse problem — the `catalog` line was **missing its closing quote**, which made bash swallow the following line into the string and misparse the rest of the file, surfacing as a syntax error at line 37 on a `(` that had been there for months. `bash -n` parses a script without executing it and catches that class of breakage immediately; it is worth running after any edit to these three scripts, and it would have caught this before a service launch did. All three scripts now know about `order` and all three parse. | TASK-089, TASK-090, TASK-091, TASK-092, TASK-094, TASK-096, TASK-097, TASK-034 |
| 2026-10-28 | v9.1 | CLARIFICATION to TASK-090, before the migration. Three points. **(1) `order_items` stores `variant_id` AND `product_id`, not "product id".** The task says "product id"; `database-design.md` specifies both, each "for analytics, no FK" and "never used to display an order". The same wording trap as TASK-084's, and the document is right: `variant_id` identifies what was actually bought, since a product has many variants. **(2) The `status` CHECK carries EIGHT values, not the six `database-design.md`'s `orders` table lists.** TASK-093's state machine names PENDING, CONFIRMED, PAID, **PROCESSING**, SHIPPED, DELIVERED, CANCELLED and **REFUNDED**; the table lists six, omitting PROCESSING and REFUNDED. The document is incomplete relative to its own later task. DECISION: all eight now. It costs nothing and spares TASK-093 a migration whose only purpose would be widening a constraint that should have been right. `database-design.md`'s `orders` row is corrected to match. **(3) `order_number` needs a NEW TABLE the document does not have.** The format is specified — `VARCHAR(20)`, `MS-20260921-0001` — but nothing anywhere says what allocates the `0001`. DECISION: a `order_number_sequence` table keyed by date, incremented with `INSERT ... ON CONFLICT DO UPDATE ... RETURNING` inside the order's own transaction. Race-free under concurrency and resets naturally each day. **The obvious alternative is wrong:** `SELECT MAX(order_number) + 1` is a read-then-write, so two concurrent checkouts can read the same maximum and collide on the unique index — the same class of defect `HINCRBY` avoids in the cart and `ON CONFLICT DO NOTHING` avoids in the customer-profile consumer. **A global PostgreSQL sequence was also rejected**, despite being simpler and race-free by design: the number would stop being a daily counter, so anyone placing an order could read total order volume off their own order number, and the digits would outgrow the four the specified example implies. A random suffix was rejected for needing a retry loop and for stopping support staff reasoning about which order came first. This takes the project to **37 tables**, from the 36 recorded after TASK-197's `service_clients`; `database-design.md`'s ownership map and coverage count are updated with it. **Not an issue for this task:** the `customers` migration's note that `database-design.md` specifies an `orders.default_address_id` FK while `customer_addresses` also carries `UNIQUE (customer_id) WHERE is_default`, and that TASK-056 should settle which survives — it did not, but `orders` references no address id at all. The shipping address is fully snapshotted into seven `shipping_*` columns, with `shipping_ward_code` kept for analytics only. The loose end belongs to `customers` and remains open there. | TASK-090, TASK-091, TASK-092, TASK-093, TASK-056, TASK-006, TASK-084 |
| 2026-10-28 | v9.2 | TASK-090 done — `V1__create_order_schema.sql` applied, five tables in one migration following inventory's V1: `orders`, `order_items`, `order_status_history`, `order_number_sequence` and this service's `outbox_events`. Flyway reports version 1 `create order schema` success. **Verified by probe against the real database, not by reading the DDL.** One order, two items and one history row were inserted, read back **on a separate connection** so persistence was proved rather than a transaction seeing its own writes, then removed. Ten constraint assertions, each wrapped so an expected rejection reports as a pass: `ck_orders_total` rejected a total 1.00 out; `ck_order_items_line_total` rejected 250.00 for 125.50 × 2; PROCESSING and REFUNDED were **accepted** while ARCHIVED was refused, which is the v9.1 decision actually exercised; `ck_orders_payment_method` refused BITCOIN; `ck_order_items_quantity` refused 0; `ck_order_status_history_to` refused ARCHIVED; `order_number` UNIQUE refused a duplicate; and the `order_items` FK refused a nonexistent `order_id`. The daily allocator returned 1 then 2 from two identical `ON CONFLICT DO UPDATE ... RETURNING` statements. `DELETE FROM orders` alone took items and history to zero, so **ON DELETE CASCADE works** — asserted by counting the children, not assumed from the DDL. **Two constraints go beyond `database-design.md` and are worth knowing about:** `ck_orders_total` (total = subtotal + shipping − discount) and `ck_order_items_line_total` (line_total = unit_price × quantity) are exact NUMERIC equality, so any future per-line rounding, tax handling, or differently-computed total needs a migration to relax them. That is the intended trade — a row that does not add up would otherwise be found by a customer reading their invoice. **A gap no constraint can close:** nothing ties `orders.subtotal_amount` to `SUM(order_items.line_total)`, because a plain CHECK cannot reference another table. The probe showed them agreeing only because agreeing values were inserted. TASK-092 must compute the subtotal from the lines rather than trust a client, and that duty now lives only here and in TASK-091's "compute all totals server-side". A trigger or DEFERRABLE constraint was rejected as hiding business logic in the schema. **A correction to v9.1:** order's `outbox_events` is the **fourth** copy, not the fifth — catalog V6, customer-auth V1, inventory V1, order V1. The fifth was miscounted by including `customer-service`'s, which the ownership map promises and no migration creates; that gap is still open. **A pre-existing inconsistency found while updating the doc:** four separate statements in `database-design.md` count tables, and TASK-197 updated only one — lines 8, 31 and 35 still said 35 while the Coverage section said 36. All four now say **37** and all four enumerate the same tables, so the next task to add one has a single consistent number to bump. **Flagged, not fixed, as outside this task:** the ownership map lists **eight** tables for `internal-identity-service` while the Coverage table counts **nine**; one of the two was already wrong before `service_clients` was added, and resolving it belongs to whoever owns that service's record. Editing the applied migration's `-- The fifth copy` comment is safe because Flyway checksums the file but this history has a single row and re-validation passes; changing a *statement* after it ran would not be. | TASK-090, TASK-091, TASK-092, TASK-093, TASK-006, TASK-197 |
| 2026-10-28 | v9.3 | UPDATE superseding one claim in v9.2, which is left intact per this log's own rule. **v9.2's closing sentence is false.** It states that editing the applied `V1__create_order_schema.sql`'s "fifth copy" comment "is safe because Flyway checksums the file but this history has a single row and re-validation passes". The row count is irrelevant and the reasoning was unfounded: Flyway's checksum is a CRC32 over **every line of the file, comments included**, and `validateOnMigrate` defaults to true, so order-service would have refused to start with `Migration checksum mismatch for migration version 1`. **Proven rather than guessed.** Flyway's `ChecksumCalculator` was reproduced line-for-line — CRC32 accumulated over each line's UTF-8 bytes with line breaks stripped, cast to a signed 32-bit int — and the pre-edit file computes exactly the `-1933882876` that was sitting in `flyway_schema_history`, while the amended file computes `-1663297276`. Reproducing the stored value from the old file is what makes the new value trustworthy rather than coincidental; without that control the calculation would have been an assertion dressed as evidence. **Project rule from here: an applied migration is immutable, comments included.** A factual correction belongs in `database-design.md` or in this log, never in a file Flyway has already hashed — and the same rule is why this entry exists instead of v9.2 being rewritten. **Recovered** by dropping the five tables and `flyway_schema_history` and letting Flyway migrate from zero, which cost nothing because the probe had already returned every table to empty, and which is strictly better evidence than `flyway repair` would have given: the log shows `Schema history table does not exist yet` → `Successfully validated 1 migration` → `<< Empty Schema >>` → `Migrating schema "public" to version "1 - create order schema"`, so the amended file is known to apply from nothing rather than merely to match a patched hash. The stored checksum and the file now agree at `-1663297276`, and the rebuilt schema is identical — 5 tables, 12 indexes, 10 CHECK constraints. The 12 counts every index: six explicit `CREATE INDEX` statements plus five primary keys and `order_number`'s UNIQUE. **One deliberate omission in the document**, unrelated to the above: `order_number_sequence` is absent from the order-service ERD, because no ERD in `database-design.md` shows a table with no relationships — none of the nine includes an `outbox_events` box either. It is specified in full in its own section. | TASK-090, TASK-091 |
| 2026-10-28 | v9.4 | UPDATE superseding the table count stated in v9.1 and v9.2, both left intact. Both say the project reaches **37 tables**; the correct figure is **38**. The error is mine and predates TASK-090: `database-design.md` maintained its count by incrementing a chain — "33 from TASK-006, plus `internal_refresh_tokens`, plus `product_reviews`" — and I extended that chain with `service_clients` and `order_number_sequence` without auditing the 33 it rested on. Counting the ownership map directly gives **38 distinct tables**: 43 per-service occurrences less the five extra copies of the shared `outbox_events`, which six services own. **The chain had drifted in three ways.** `districts` was dropped by address-service V2 in Vietnam's 2025 two-tier reform, which moved `wards` to hang directly off `province_code`; the ownership map reflects that and the arithmetic never did. The Coverage table still counted `address-service` at **4** where the map lists three, and `internal-identity-service` at **9** where the map lists eight — the latter was already wrong before `service_clients` arrived, and v9.2 flagged it as out of scope without noticing it also invalidated the headline. All four count statements now read 38, and both Coverage rows match the map. **The lesson, and the reason this entry exists:** a derived number maintained by hand drifts silently, because every increment looks locally correct. The document now states that the figure is counted from the map rather than incremented, so the next task to add a table should recount instead of adding one. **Also superseded: TASK-053's description.** It names "Vietnam provinces, districts, wards"; `districts` no longer exists, so the dataset to import has two levels under `countries`, not three. | TASK-053, TASK-090, TASK-006, TASK-197, Q-004 |
| 2026-10-28 | v9.5 | TASK-200 done — the service-token client is extracted from `cart-service` into `common`, where `order-service` (TASK-091) and later `payment-service` consume one implementation instead of a copy each. Same extract-at-two rule TASK-199 used for the protos: extract when a **second** consumer needs the same non-trivial thing, not when the first one does. **Five classes moved, not the four scoped.** `ServiceTokenClient` throws `UpstreamUnavailableException`, which lived in `cart-service`, and `common` cannot reference `com.ministore.cart` — so it moved too, and belongs there on its own merits beside the `BadRequestException`, `ConflictException` and `ResourceNotFoundException` already in that package. Five cart-service files referenced it; only `StockCheckClient` did not need an import change, because its single mention is in a comment. **Two shape changes were forced by the move, both worth knowing for the next extraction.** The `@Component` had to go: a service's `@SpringBootApplication` component-scans its own package, so an annotated class under `com.ministore.common` is never found — it would have failed as a missing bean, not as a compile error. It is now a plain `public final class` that each consumer declares as a `@Bean`, matching `AnyAudienceValidator`. `@EnableConfigurationProperties(ServiceTokenProperties.class)` is required for the same root cause, since `@ConfigurationPropertiesScan` on `CartApplication` covers `com.ministore.cart` and the record now sits outside it; without it the record would bind to all-null fields rather than fail. **And the constructor now takes a built `RestClient` instead of a `RestClient.Builder`.** The injectable `Builder` *bean* needs `spring-boot-starter-restclient`; the static `RestClient.builder()` does not. That distinction is what kept the starter out of `common` and therefore off all eleven classpaths, including `api-gateway` and `notification-service`, which will never issue a token. A static `withDefaultTransport` holds the 5s read timeout in `common` as policy rather than a choice each consumer re-makes — and re-makes differently — leaving the consumer's `@Bean` a single line. `cart-service`'s `spring-boot-starter-restclient` was removed as now-unused, along with the four-line comment that explained why it was there. **`ServiceTokenFlowTest` stays in `cart-service`**, contrary to how this task was first scoped: it constructs `ProductLookupClient` and the generated gRPC stubs, and `common` must not depend on `contracts` or protobuf would land on all eleven classpaths. Only its imports changed, plus its wiring now calls `withDefaultTransport` rather than the constructor, so the factory and its timeout are on the tested path instead of being bypassed by the test's own setup. **Evidence.** The installed `common` jar was inspected for all five classes before trusting the install — the `~/.m2` step is invisible to a service otherwise, and this project has twice served stale bytecode. cart-service's 60 tests pass unchanged, and the test log is itself proof the moved class is the one executing: it now reads `c.m.common.client.ServiceTokenClient` and carries the new generic message naming `client 'cart-service'`, where the old text hard-coded `CART_SERVICE_CLIENT_SECRET` and would now misdirect anyone debugging a different caller. All twelve reactor modules SUCCESS. **No coverage was added in `common`** for the extracted class; cart-service's suite is what guards it, which is honest but means the owning module tests only `AnyAudienceValidator`. **Still outstanding before TASK-091 can call anything:** `service_clients` holds exactly one row, `cart-service` with `{product:read,inventory:read}`, so `order-service` needs its own row, its own BCrypt `secret_hash` and an `ORDER_SERVICE_CLIENT_SECRET` in the git-ignored `.env`. | TASK-200, TASK-197, TASK-091, TASK-199 |
| 2026-10-29 | v9.6 | NOTE, not a task completion. **TASK-053 remains open.** A development fixture now seeds the address hierarchy so TASK-091 can be built: `infra/postgres/dev-seed/01-address-hierarchy-dev.sql` inserts `VN`, provinces `1` Ha Noi and `79` Ho Chi Minh City, and four wards. Before it, `address-service` held `countries=0 provinces=0 wards=0`, so every address creation returned `400 UNKNOWN_WARD` and TASK-091's "validate that the chosen address belongs to the customer" had nothing to validate against. **The ward codes and names are invented, and that is stated in the file's own header.** Real Vietnamese ward codes are five digits — Phuong Phuc Xa is `00001` — so the fixture uses `9xxxxx`, which cannot collide with a genuine code and makes every fixture row identifiable for deletion when the real dataset lands. The names begin `DEV` so that an order's snapshotted address announces itself rather than looking like a real Hanoi address several phases from now, and `type` is `DEV-FIXTURE` rather than `Phuong`. What IS real: `VN` / `Vietnam` / `+84` are ISO 3166-1 alpha-2 and the E.164 calling code, and `1` and `79` are long-standing GSO codes for two municipalities that survived the 2025 two-tier reform. **Why it is not a Flyway migration and not under `infra/postgres/init`:** `db/migration` would apply invented data to every environment permanently, and `infra/postgres/init` is mounted at `/docker-entrypoint-initdb.d`, so it would run automatically on any fresh volume. `infra/postgres/dev-seed` is mounted nowhere, so it runs only when a human runs it. **Why a fixture at all, rather than the real import:** post-reform ward codes could not be sourced reliably — the 2025 reform merged roughly 10,000 communes into about 3,300 and reassigned their codes — and inventing plausible five-digit codes would have been strictly worse than inventing obvious six-digit ones, because they would have been indistinguishable from real data to every later task. TASK-052 chose natural government keys precisely so the published dataset could be trusted as identity; honouring that means not forging it. **Verified through the API rather than by counting rows:** `GET /api/v1/addresses/wards/900101` — the exact endpoint `customer-service`'s `AddressHierarchyClient` calls — returns the full resolved chain, ward through province to country. **Stated limit:** that proves `address-service`'s half only. Creating an address through `customer-service` end to end is still unproven, since it needs that service running and a customer token; TASK-091 is what will exercise it. Idempotent via `ON CONFLICT DO NOTHING`, and ASCII-only deliberately — the database is UTF8 and diacritics would store fine, but a fixture should not double as a test of psql's encoding handling on Windows. | TASK-053, TASK-091, TASK-052, TASK-056, Q-004 |