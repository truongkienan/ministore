# MiniStore — API Design

TASK-191. **The endpoint catalogue is generated, not written here.** This document holds the
three things a generator cannot produce.

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-12-13 |
| Covers | TASK-191 — OpenAPI per service, aggregated at the gateway, and the gRPC contracts |
| Status | Written, and **fetched from the running stack on 2026-12-23** — the gateway returns a valid `openapi: 3.1.0` document, each service answers `401` (enabled and auth-gated, not 404), so springdoc works across the stack; see the note at the end |

This file was an 8-line placeholder promising to be "filled in as each service's endpoints are
built, from Phase 4 onward". Phases 4 through 13 are done, so it had been pending for ten
phases. **It is not filled with a hand-written endpoint table, and that is the decision**: a
hand-maintained catalogue of a hundred-odd endpoints is stale the first time somebody adds a
query parameter, and this project already has four documents that drifted (v11.68, TASK-189,
TASK-190). What springdoc generates, springdoc owns.

## Where the generated specs are

Every service serves its own spec. `common` carries `springdoc-openapi-starter-webmvc-ui`, so a
twelfth service inherits it without anybody remembering to — the same reasoning that puts web,
validation, oauth2-resource-server and actuator there.

| What | Where |
|---|---|
| One service's spec | `GET /v3/api-docs` on that service's own port |
| One service's spec, through the gateway | `GET /api/v1/docs/<service-name>/v3/api-docs` |
| **All eleven, in one picker** | `http://localhost:8090/swagger-ui.html` |

**springdoc 3.2.0, and the version is a compatibility decision rather than "the latest".**
springdoc's own FAQ maps Spring Boot 4.1.x to the 3.1.x–3.2.x range; 3.2.1 is newer but is built
for the 4.2.x line, and this project is on 4.1.1. Reversal trigger: moving the parent to Boot
4.2.x. The `webmvc` starter, not `webflux`: this gateway is Spring Cloud Gateway's **servlet**
flavour, and the reactive starter would register nothing and fail silently.

### It is off by default, deliberately

`springdoc.api-docs.enabled` and `swagger-ui.enabled` both default to `false`, from
`${OPENAPI_ENABLED:false}`. `/v3/api-docs` publishes the whole API shape — admin and internal
endpoints included, with every schema — and v11.98 refused to expose `/actuator/metrics` for
exactly that reason.

**Disabled rather than secured, because that needs no SecurityConfig change in eleven services:**
a disabled springdoc endpoint does not exist, so it answers **404 rather than 401**, and
`/actuator/**` stays the only `permitAll` path. Set `OPENAPI_ENABLED=true` in `infra/.env` for
local work.

Reversal trigger: an external consumer needing the contract — at which point the spec is
**published as a file from CI**, not served from a running production service.

### The docs routes are the only rewriting the gateway does

Ten routes under `/api/v1/docs/<service-name>/v3/api-docs` carry `RewritePath` back to
`/v3/api-docs`. Everywhere else the gateway deliberately does **not** rewrite (v3.6): a request
has one path at the gateway and at the service, which keeps logs and correlation IDs comparable.

A spec has no such requirement — nothing correlates a documentation fetch — and the alternative
was relocating each service's docs under a prefix the gateway already routes, which would give
**catalog's docs a public posture and internal-identity's a token-required one**. One uniform
path, one posture. They are declared **first**, because Spring Cloud Gateway matches in
declaration order and several of these paths sit under prefixes routed below.

## 1. What OpenAPI cannot express: the permission per endpoint

**This is the gap that justifies the document.** Authorization lives in `@PreAuthorize`
expressions, which springdoc does not read — so a generated spec shows an admin endpoint as
merely "secured" when it actually demands a specific authority. Twenty-two distinct permissions
are in use:

| Area | Permissions |
|---|---|
| Internal users | `user:read`, `user:create`, `user:update` |
| Roles | `role:read`, `role:create`, `role:update`, `role:delete` |
| Categories | `category:read`, `category:create`, `category:update`, `category:delete` |
| Products | `product:read`, `product:create`, `product:update`, `product:delete` |
| Inventory | `inventory:read`, `inventory:update` |
| Orders | `order:read`, `order:update` |
| Customers | `customer:read` |

Held by the three **seeded** roles — ADMIN, CATALOG_MANAGER and ORDER_MANAGER. **There is no
seeded SUPPORT_AGENT** (v11.19); the one in a developer's database was created at runtime by an
earlier task. `customer:read` belongs to ORDER_MANAGER.

Two things about these that a spec would not tell you either:

- **A permission change reaches a member at their next token REFRESH, not their next sign-in**
  (v11.20). `InternalTokenRefreshService` re-reads roles and permissions each time.
- **Validation runs before authorization.** An unauthorised caller posting an invalid body gets
  **400, not 403**, so the request schema is learnable without permission. Not a bypass: a valid
  body from the same account returns 403 and writes nothing (v11.19, probed).

## 2. What OpenAPI cannot express: two account domains

A generated document shows "bearer token" and a reader reasonably assumes one kind. There are
**two, with separate signing key pairs**, and `OpenApiConfig` names both as distinct security
schemes:

| Scheme | Issued by | Accepted on | Never accepted on |
|---|---|---|---|
| `customerToken` | customer-auth-service | `/api/v1/shop`, `/cart`, `/orders`, `/customers`, `/payments` | any dashboard endpoint |
| `internalToken` | internal-identity-service | `/api/v1/internal`, `/api/v1/admin` | the storefront's own endpoints |

A customer token at a dashboard endpoint **fails signature verification before any claim is
read** (TASK-047) — the refusal is cryptographic, not a role check.

Three behaviours worth knowing before reading any 401 here:

- **Two different 401s come back** (v11.31, probed live). Spring Security's rejection of a
  missing or expired token carries a **zero-byte body** plus a `WWW-Authenticate` header; an
  application 401 from the auth endpoints carries the full envelope (`INVALID_CREDENTIALS`,
  `INVALID_REFRESH_TOKEN`). A client must refresh on the first and never the second.
- **`ErrorResponse` is `@JsonInclude(NON_NULL)`**, so `fieldErrors` is **absent, not empty** —
  reading `body.fieldErrors.length` throws on every ordinary error.
- **A chain with no authentication mechanism answers 403, not 401** (v11.42, probed), because a
  401 is a challenge issued by an `AuthenticationEntryPoint` that a mechanism contributes.

## 3. The gRPC contracts

Two synchronous service-to-service contracts, in `services/contracts/src/main/proto/`. They are
**not** in any OpenAPI document — gRPC has its own IDL, and the `.proto` file is the contract.
`ContractShapeTest` pins both full method paths, so a rename breaks the build rather than the
wire.

### `ministore.catalog.v1.ProductLookup` — catalog-service, port 9094

`rpc GetVariants(GetVariantsRequest) returns (GetVariantsResponse)`

| Message | Fields |
|---|---|
| `GetVariantsRequest` | `repeated string variant_ids = 1` |
| `GetVariantsResponse` | `repeated VariantDetail variants = 1`, `repeated string missing_variant_ids = 2` |
| `VariantDetail` | `variant_id`, `product_id`, `product_slug`, `sku`, `product_name`, `variant_name`, `unit_code`, `price`, `currency`, `purchasable`, `image_url`, `image_alt` |

**`missing_variant_ids` is a separate field rather than an error**, because a cart holding a
variant that has since been archived is an ordinary state, not a failure — the caller needs to
know *which* ids went away while still getting the rest.

**`price` is a `string`, and `currency` sits beside it.** A float price is wrong before it is
rounded; a decimal string survives the wire exactly. The currency is per **variant** (TASK-196),
not per store, so a response without it cannot be interpreted.

### `ministore.inventory.v1.StockCheck` — inventory-service, port 9095

`rpc CheckAvailability(CheckAvailabilityRequest) returns (CheckAvailabilityResponse)`

| Message | Fields |
|---|---|
| `CheckAvailabilityRequest` | `repeated RequestedLine lines = 1` |
| `RequestedLine` | `variant_id = 1`, `int32 quantity = 2` |
| `CheckAvailabilityResponse` | `bool all_available = 1`, `repeated LineAvailability lines = 2` |
| `LineAvailability` | `variant_id`, `int32 requested`, `int32 available`, `bool sufficient` |

**`all_available` plus per-line detail, not one or the other.** The caller's common case is a
single boolean; the shopper's case needs to know *which* line is short and by how much.

### Three things about calling these

- **The target host is configurable and was once hard-coded** (v13.0). `cart-service` and
  `order-service` read `static://${CATALOG_GRPC_HOST:localhost}:${CATALOG_GRPC_PORT:9094}`. Only
  the port used to be configurable, so a containerised cart-service dialled **its own container**.
- **A gRPC deadline covers the entire RPC including every retry attempt** (v13.2), so the
  channel's own `retryPolicy` cannot survive a cold start — a 3s deadline consumed by attempt one
  leaves nothing for attempt two. `TransientRetry` in `common` re-invokes a `Supplier`, which
  rebuilds the stub and gives each attempt a **fresh deadline**.
- **The error codes are the diagnosis** (v13.1). `UNAVAILABLE` means the host is wrong;
  `DEADLINE_EXCEEDED` means the channel **connected** and the deadline expired against a cold JVM.
  Likewise `UnknownHostException` is the unresolvable case and `ConnectException` is not.

## Conventions

Paths, versioning, the error envelope and the error-code vocabulary are fixed in
[coding-conventions.md](coding-conventions.md) and are not repeated here.

## What the first fetch found — done 2026-12-23

**The specs HAVE now been fetched from the running stack**, and the result settles the worry this
section was written around. The whole containerised stack came up (`OPENAPI_ENABLED=true` in the
git-ignored `infra/.env`, 19/19 healthy), and each `/v3/api-docs` was requested **from inside the
network**:

- **The gateway returns a valid `openapi: 3.1.0` document** — so springdoc 3.2.0 reflects cleanly
  over Spring Boot 4.1 at runtime. That is the thing a version mismatch would break having compiled
  perfectly, and it does not break. The gateway's `paths` are empty, which is correct: a gateway
  has no `@RestController`, so there is nothing for springdoc to reflect.
- **Each service's `/v3/api-docs` answers `401`, not `404`.** That is the discrimination the yaml
  comment set up: 404 would mean springdoc is disabled, 401 means it is **enabled, mapped, and
  behind the resource-server chain**. So springdoc works on the services too — the endpoint exists
  and is secured.

**THE API SHAPE IS AUTH-GATED ON PURPOSE, AND THAT IS NOT A DEFECT TO "FIX".** Only `/actuator/**`
is `permitAll`; `/v3/api-docs` is not, because the document lists admin and internal endpoints and
publishing it unauthenticated would disclose the whole surface. So the aggregated swagger-ui served
at the gateway's `/swagger-ui.html` (verified: `200`) shows the picker, and loading any one
service's spec through it requires the viewer to be an authenticated staff user — the gateway
proxies the docs path to the service, carries no token of its own, and the service answers 401
without one. Making those paths `permitAll` would be a security regression, so it is deliberately
not done.

**Reversal trigger:** an external consumer that must read the contract without a staff token — at
which point the spec is published as a static file from CI (the decision TASK-191 already recorded),
rather than opening the live endpoint.

The version was chosen from springdoc's published compatibility matrix; the live fetch is now the
evidence, not the matrix.