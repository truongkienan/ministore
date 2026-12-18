# MiniStore — Authentication and Authorization

| Field | Value |
|---|---|
| Version | v1.1 |
| Created | 2026-09-21 |
| Updated | 2026-09-28 |
| Covers | TASK-007 — authentication and authorization architecture; resolves Q-003. TASK-048 — service-to-service trade-offs. |

## Two account domains

Customers and employees are separate systems that happen to run side by side. They share no
table, no token, and no code path.

| | Customer domain | Internal domain |
|---|---|---|
| Issued by | `customer-auth-service` | `internal-identity-service` |
| Issuer (`iss`) | `https://auth.ministore.local/customer` | `https://auth.ministore.local/internal` |
| Audience (`aud`) | `ministore-storefront` | `ministore-dashboard` |
| Signing key pair | **its own** | **its own** |
| Authorization model | none — a customer acts only on their own data | RBAC: roles → permissions |
| Used by | Angular client app | Angular dashboard app |

### Separate signing keys, not just separate claims

This is the decision that makes the separation real.

If both domains signed with one key, then a customer token reaching a dashboard endpoint would
be *cryptographically valid* — only an audience check would stop it. One missing check, one
misconfigured route, and a shopper has admin access.

With separate key pairs, a customer token fails **signature verification** at the dashboard
before any claim is examined. The separation is enforced by cryptography rather than by
remembering to write an `if`.

Each service fetches the public keys it needs from the corresponding JWKS endpoint and caches
them. Dashboard services trust only the internal issuer's key; storefront services trust only
the customer issuer's key.

## Token structure

### Customer access token

```json
{
  "iss": "https://auth.ministore.local/customer",
  "aud": "ministore-storefront",
  "sub": "9f1c2e7a-...",
  "typ": "access",
  "email": "customer@example.com",
  "iat": 1790000000,
  "exp": 1790000900,
  "jti": "018f3c..."
}
```

No roles, no permissions. A customer is authorized by ownership — the order belongs to them or
it does not — which is checked against `sub` in the service, never from a claim.

### Internal access token

```json
{
  "iss": "https://auth.ministore.local/internal",
  "aud": "ministore-dashboard",
  "sub": "3b8d1f04-...",
  "typ": "access",
  "username": "an.truong",
  "roles": ["CATALOG_MANAGER"],
  "perms": ["product:read", "product:update", "inventory:read"],
  "iat": 1790000000,
  "exp": 1790000900,
  "jti": "018f3d..."
}
```

`perms` is the flattened result of the effective-permissions query in `database-design.md`,
resolved once at login.

**Size cap:** if a user's permission set exceeds roughly 50 entries the token grows past a
comfortable header size. Above that threshold, omit `perms`, carry a `perm_version` integer
instead, and have services read the permission set from the Redis cache keyed by `sub`. The
cache is populated at login and invalidated on any role or grant change (TASK-009).

### Service token

```json
{
  "iss": "https://auth.ministore.local/internal",
  "aud": "ministore-internal",
  "sub": "svc:inventory-service",
  "typ": "service",
  "scope": ["inventory:write"],
  "exp": 1790000600
}
```

A third audience, `ministore-internal`, that neither app can obtain.

## Lifetimes

| Token | Lifetime | Rationale |
|---|---|---|
| Customer access | 15 min | Short enough that a leaked token expires quickly |
| Customer refresh | 30 days | Shoppers should not re-enter a password weekly |
| Internal access | 15 min | Same |
| Internal refresh | **12 hours** | Deliberately shorter — privileged accounts, roughly one work shift |
| Service token | 10 min | Machine-obtained and auto-renewed; no human is inconvenienced |

## Password and token storage

**Passwords: BCrypt, cost factor 12.** Slow by design. Never MD5, never SHA-family, never
unsalted — BCrypt generates and embeds its own salt.

**Refresh tokens: SHA-256 of the token value**, stored in `token_hash`. The raw token is never
persisted, so a database leak yields nothing usable. Plain SHA-256 is correct here and BCrypt
would be wrong: refresh tokens are high-entropy random values, not guessable human passwords,
so deliberate slowness buys nothing and costs latency on every refresh.

**Lockout.** Five consecutive failures set `locked_until` to fifteen minutes ahead; a success
resets `failed_login_attempts` to zero. This is what the `failed_login_attempts` and
`locked_until` columns specified in Passes 1 and 2 are for.

**Client-side storage.** The access token is held in memory only — never `localStorage`, which
is readable by any injected script. The refresh token is an `HttpOnly; Secure; SameSite=Strict`
cookie, unreadable by JavaScript entirely.

## Where tokens are validated

**Both at the gateway and again in each service.**

| Layer | Checks |
|---|---|
| `api-gateway` | Signature against JWKS, `exp`, `iss`, `aud` matching the route's domain. Rejects early. **Strips any inbound `X-User-*` header** so a client cannot forge identity. |
| Each service | Signature, `exp`, `iss`, `aud` — **again**, independently — then the specific permission the endpoint requires. |

The duplication is the point. Network position is not authentication: a service must reject an
unauthenticated call that arrives directly, bypassing the gateway. That is exactly the test
TASK-048 specifies. Validating a signature against a cached public key costs microseconds and
requires no network call.

## Service-to-service authentication (resolves Q-003)

Two mechanisms, chosen by whether a human triggered the call.

**User-initiated calls propagate the user's token.** When `cart-service` calls
`catalog-service` for a price because a customer opened their cart, the customer's JWT travels
in the `Authorization` header. The downstream service validates it identically and keeps full
end-user context for authorization and audit.

**Event-driven and background work uses a service token.** When `inventory-service` consumes
`OrderCreated`, no user is present — the event may be processed minutes later, or on retry. The
service obtains its own token via client credentials from `internal-identity-service` and
renews it automatically.

The audit trail therefore always answers "who did this?" with either a person or a named
service, never with nothing.

Services reject `aud: ministore-storefront` tokens on internal endpoints, so a customer token
forwarded beyond its intended hop still fails.

### The three models, and why two were rejected (TASK-048)

| Model | How a callee knows who is calling | Why not the default |
|---|---|---|
| **Propagated user token** | The caller forwards the end user's JWT; the callee verifies the signature itself | Chosen for user-initiated calls. Needs a user to exist, so it cannot serve event-driven work. |
| **Dedicated service token** | The caller presents its own token, `aud: ministore-internal`, `sub: svc:<name>` | Chosen for event-driven and background work. Requires a client registry that does not yet exist — see below. |
| **Network-level trust** | The callee assumes anything reaching it came through the gateway | **Rejected.** A single misconfigured route, a port exposed by accident, or a compromised pod inside the cluster makes every internal endpoint open. It also makes the audit trail unfalsifiable rather than merely wrong. |

Network-level trust is the one worth being explicit about, because it is the model
a team drifts into by omission rather than choosing. Every service validating the
signature independently is what makes the drift impossible: a call arriving
directly on a service port, bypassing the gateway entirely, is rejected with 401
exactly as one arriving through it would be. TASK-048 verified this against a
running service with no token, a customer token, a malformed token and forged
`X-User-*` headers.

#### What network position still affects

Authentication does not depend on network position. **Attribution does.**

`CurrentUser` reads `X-Forwarded-For` ahead of `getRemoteAddr()`, because behind
the gateway the latter is the gateway itself. That header is a client-supplied
string. Measured behaviour:

| Path | Forged `X-Forwarded-For` | Recorded in `audit_logs` |
|---|---|---|
| Through the gateway | `198.51.100.42` | `127.0.0.1` — the gateway replaced it |
| Directly to the service port | `203.0.113.99` | `203.0.113.99` — forgery succeeded |

So an audit record's IP is trustworthy only to the extent the gateway is the sole
ingress. The authorization decision is safe either way; the question of *where a
request came from* is not. Closing that gap is a deployment concern — a
NetworkPolicy admitting traffic to service ports only from the gateway — and
belongs with Phase 17, not with application code.

The gateway also strips every inbound `X-User-*` header, so no service can be
tricked into trusting a forged identity header instead of a verified signature.
No service reads those headers today; the strip exists so that a future one
cannot be made to.

#### Service tokens are deferred to their first consumer

The mechanism is decided but not built, because two things needed to build it do
not exist:

- **No client registry.** `database-design.md` specifies no `service_clients`
  table and no `client_id` or `client_secret` column across any of its 35 tables.
  Client-credentials issuance needs one, plus a scheme for storing and rotating
  the secrets.
- **No consumers.** No service calls another yet. Scopes cannot be chosen
  sensibly without knowing which calls they authorize; guessing them produces a
  registry that the first real caller has to change anyway.

The first genuine service-to-service call is `cart-service` → `catalog-service`
for pricing, in Phase 8. That is the point at which issuance should be built, with
the registry designed against a caller that actually exists.

#### Built in TASK-197 — the registry and the issuance endpoint

The deferral above is now resolved; it is kept as the record of why the mechanism
waited. Phase 8 reached that call, and `cart-service` is the caller the registry
was designed against.

**The registry.** `service_clients` in `internal-identity-service`, specified in
`database-design.md`. The primary key is the service's own name, so it becomes the
token subject directly. Scopes are a `TEXT[]`, chosen per client rather than
guessed: `cart-service` holds `{product:read}` and nothing else.

**The endpoint.** `POST /api/v1/auth/internal/service-token`, taking `clientId`
and `clientSecret` and returning `accessToken`, `tokenType` and `expiresIn`. It
sits under the already-public `/api/v1/auth/internal/**` prefix, correct for the
same reason it is correct for `/login`: a caller with no token is exactly who the
endpoint exists to serve, and the credentials in the body are the authentication.

**No refresh token is issued, deliberately.** A human session needs one because
the password is not available to re-present. A service always holds its own
credentials, so renewal is simply re-authentication — which is also why a 10-minute
lifetime costs nothing.

**Every failure answers identically.** An unknown client, a wrong secret and a
disabled client all return `401` with code `INVALID_CLIENT` and the same message.
Distinguishing them would let a caller enumerate which service clients exist. The
BCrypt comparison also runs against a dummy cost-12 hash when the client is
unknown, so response timing does not leak the same fact that the status code was
careful not to.

**One trap worth recording.** The service first signalled refusal with Spring
Security's `BadCredentialsException`. That matches no handler in
`GlobalExceptionHandler`, so it fell through to the `Exception` catch-all: a wrong
client secret answered **500** and was logged at ERROR with a stack trace, making
routine bad credentials look like a crash. It is the same mechanism the handler's
own `AccessDeniedException` note describes — thrown inside the DispatcherServlet,
it reaches the advice before `ExceptionTranslationFilter` can convert it. Any
service throwing a Spring Security exception from inside a controller will hit
this. The fix is a `BusinessException` subclass carrying the status and code.

**What Stage 1 left undone** was acceptance: no resource server recognised
`ministore-internal`, so a service token was rejected everywhere, including by
`internal-identity-service`'s own decoder. Stage 2 fixes that.

#### Stage 2 — who accepts a service token, and what it may do

**`AnyAudienceValidator` in `common`.** Spring ships no OR-combining audience
validator, and neither obvious construction works: `JwtAudienceValidator` takes a
single audience, and `DelegatingOAuth2TokenValidator` is AND — so composing two
audience validators rejects *every* token, since no token carries both. The class
accepts a token whose `aud` matches any configured audience, drops null and blank
audiences so a service can pass an optional one unguarded, and throws at
construction if nothing usable remains rather than silently rejecting everything
at runtime.

It is a plain class, not a bean. A bean in `common` would exist wherever `common`
is on the classpath and collide with the `JwtDecoder` each service already
defines; each service constructs it with the audiences *it* accepts.

**`catalog-service` and `inventory-service` accept both audiences. The gateway
does not.** No service-to-service call routes through `api-gateway` — the one that
exists (`customer-service` → `address-service`) goes direct, and
`cart-service` → `catalog-service` is direct gRPC. A service token arriving at the
external ingress is therefore never legitimate, so accepting it there would widen
the surface for no gain.

`cart-service` and `customer-service` are untouched and need no change: they
verify with the *customer* key, so an internal-signed service token fails their
signature check before any claim is read.

**Authorities come from different claims for different token types.** An access
token's come from `perms`, the permissions table. A service token's come from
`scope`, the `service_clients` registry. Neither can borrow the other's rights by
adding a claim, and this is asserted in both directions. Anything else — a
`password_change` token, say — still receives nothing.

**Scopes are enforced, not decorative.** `ProductLookup.getVariants` now requires
`hasAuthority('product:read')`. Authentication alone used to suffice, which meant
any holder of a valid internal token could call it; worse, a gRPC method added to
that server later would have been open to every service by default. Now
`cart-service` holds `{product:read}` and nothing more. A dashboard access token
does **not** satisfy the check, because its authorities come from `perms` — intended,
since this edge exists for services and no dashboard caller uses gRPC.

No inventory method requires a scope yet, as inventory has no service caller. Its
converter matches catalog's anyway, so the rule does not differ by service.

**A Spring Security 7 behaviour worth knowing.** `JwtAuthenticationConverter`
appends a `FactorGrantedAuthority` recording *how* the caller authenticated —
`FACTOR_BEARER` for a bearer token, alongside `FACTOR_PASSWORD`, `FACTOR_WEBAUTHN`,
`FACTOR_X509` and others. So the authority list is never empty, even for a token
granted nothing. Harmless for `@PreAuthorize`, which asks whether a specific
authority is present, but it breaks any assertion written as `containsExactly(...)`
or `isEmpty()` against Spring Security 6.

#### Stage 3 — the caller

`cart-service` holds its own credentials in the environment and obtains a token
through `ServiceTokenClient`, which caches it and renews a minute before expiry.

**Lazy, not scheduled.** There is no background thread to manage or to reason
about during shutdown, and the token is only needed on the path that uses it. The
cost is that the first call after an expiry pays the issuance latency — for a
ten-minute token, roughly once per ten minutes. The read path is lock-free: a
volatile field is checked and returned, and only a renewal synchronises, with a
re-read inside the lock so a burst of concurrent cart renders produces one
issuance request rather than a burst of them.

**The token is attached by `BearerTokenAuthenticationInterceptor`**, which
spring-grpc already provides, constructed with a `TokenSupplier` rather than a
token. That is what makes renewal need no scheduler: the supplier is consulted on
every call, so `ServiceTokenClient` decides then whether the cached token is still
fresh. A token captured once at startup would work for ten minutes and then fail
permanently.

**Every dependency failure becomes 503, never a stale or partial answer.** A cart
shown with stale prices is worse than one that fails, because `order-service`
snapshots price at checkout — so a stale display price differs from what the
shopper is charged. A gRPC `StatusRuntimeException` is translated rather than
allowed to escape; left alone it would reach `GlobalExceptionHandler`'s `Exception`
catch-all and be reported as 500, the same trap Stage 1 hit. `UNAUTHENTICATED` and
`PERMISSION_DENIED` are logged as operator errors, since no retry fixes a wrong
secret or a missing scope, but the shopper is told only that a dependency is
unavailable.

**The proto is a copy, not a shared module.** `cart-service` holds a byte-identical
`product_lookup.proto`, generating client stubs into `com.ministore.catalog.grpc` —
the package names the contract's owner, not the generating module. A shared
contracts module is the better design for a wire contract and is recorded as
TASK-199; doing it here would mean refactoring both catalog and inventory inside a
cart task. The duplication is safe for now because the tests exercise the real
server, which is what catches incompatible drift.

**What is proven, and how.** The literal end-to-end call cannot be made yet:
`cart-service` has no endpoint that triggers a cart render until TASK-084, so the
proof is in two halves that together leave nothing untested. An in-process gRPC
test shows cart's token arriving as a Bearer credential, being reused while fresh,
being renewed inside the window, and every failure becoming 503. Live checks
against running services show catalog accepting `ministore-internal`, refusing a
missing token with `UNAUTHENTICATED`, and refusing a service token without
`product:read` with `PERMISSION_DENIED`. That last one matters most: without it, a
successful call was equally consistent with the scope check doing nothing.

### The 401 challenge is sanitised in every chain — TASK-161, and it takes one line each

Spring Security 7's RFC 9728 support appends
`resource_metadata="http://<this service>/.well-known/oauth-protected-resource"` to every
`WWW-Authenticate` header, and the gateway rewrites `Host` to the downstream service — so a
browser receiving a 401 learned the **internal topology**: host, port and all. Measured on
`/api/v1/customers/me`, which disclosed `http://localhost:8096/...`.

`BearerChallenge.withoutResourceMetadata()` in `common` is passed to `.authenticationEntryPoint(...)`
on **all nine** resource-server chains. The error detail is deliberately kept — it describes the
caller's token, not this system.

**`oauth2ResourceServer` takes no entry point from the application context**, so a chain added
later that forgets this leaks again, silently. `BearerChallengeCoverageTest` asserts all nine
pass it, and `BearerChallengeTest` checks **both directions** — that the detail survives the
strip, and that Spring's unmodified entry point still leaks — so an upgrade changing either shows
up as a failure rather than a silent regression.

**`setResourceMetadataParameterResolver(request -> null)` does not work**: it stringifies the
null into `resource_metadata="null"`, which is worse than the leak it replaces.

### Every internal account's first login is a forced password change

`InternalUser`'s administrator constructor sets `must_change_password = true` **unconditionally**,
and `BootstrapAdminRunner` does the same for the bootstrap account — so this is every internal
user's first login, not a fresh-database edge case.

That login returns a **scoped token**, and its shape is the point:

| Property | Value | Why |
|---|---|---|
| Lifetime | **5 minutes** (`TokenService.PASSWORD_CHANGE_TTL`) | Long enough to choose a password, short enough that an abandoned one is harmless |
| `roles` claim | **absent** | |
| `perms` claim | **absent** | |
| At a dashboard endpoint | **403** | Authenticated, **without authority** — which is the honest description of the state |

A 403 rather than a 401 matters: the holder *is* authenticated, so challenging them again would
be wrong, and a client that retried the login would loop.

### The client-side storage claim is now implemented — TASK-209

The section above has specified an `HttpOnly; Secure; SameSite=Strict` refresh cookie since
Phase 4. **For nine phases the code did the opposite** — `CustomerAuthController` returned the
refresh token in the JSON body and read it back from the request body, so the client kept it in
`localStorage` for its full 30-day life. v11.31 recorded that as a deviation; TASK-209 closed it,
and the document needed no change because **it was right all along**.

Three things that made the fix smaller than it looked, each of which had been assumed to block it:

- **`SameSite=Strict` is sent.** Same-site is registrable domain plus scheme and **ports do not
  participate**, so `localhost:4200` → `localhost:8090` is cross-**origin** and same-**site**.
  Production is same-origin anyway.
- **`Secure` works on plain-HTTP localhost**, browsers treating it as a trustworthy origin — so
  the attribute need not be dropped in development, which would have been the version that
  silently ships insecure.
- **CORS already allowed credentials.** Only `withCredentials` on the client was missing — and it
  is required on **login**, not just refresh: a cross-origin `Set-Cookie` is **discarded** unless
  the request carried credentials, so without it login appears to succeed and the session dies
  fifteen minutes later with nothing logged.

**The server rotates on refresh**, so `/refresh` must re-issue the cookie. Miss that and the
first refresh works while the second fails — which reads as a 15-minute session.

## Sequence — register

```mermaid
sequenceDiagram
    participant C as Angular client
    participant G as api-gateway
    participant A as customer-auth-service
    participant K as Kafka
    participant P as customer-service
    participant N as notification-service
    C->>G: POST /api/v1/auth/register
    G->>A: forward
    A->>A: check email unique
    A->>A: BCrypt hash, cost 12
    A->>A: mint customer_id (UUID v7)
    A->>A: ONE TX - insert credentials + outbox row
    A-->>C: 201 Created
    A->>K: CustomerRegistered (outbox relay)
    K->>P: create profile with same customer_id
    K->>N: send welcome email
```

The credential row and the outbox row are written in **one local transaction**. No tokens are
returned — registration and login are separate steps.

## Sequence — login

```mermaid
sequenceDiagram
    participant C as Angular client
    participant G as api-gateway
    participant A as customer-auth-service
    C->>G: POST /api/v1/auth/login
    G->>A: forward
    A->>A: load credentials by email
    A->>A: reject if locked_until is in the future
    A->>A: BCrypt verify
    alt password wrong
        A->>A: failed_login_attempts += 1, lock at 5
        A-->>C: 401 Unauthorized
    else password correct
        A->>A: reset failed_login_attempts
        A->>A: sign access token, 15 min
        A->>A: store SHA-256 of refresh token
        A-->>C: 200 + access token in body
        A-->>C: refresh token as HttpOnly cookie
    end
```

The failure response is identical whether the email is unknown or the password is wrong —
distinguishing them tells an attacker which accounts exist.

## Sequence — refresh, with rotation and reuse detection

```mermaid
sequenceDiagram
    participant C as Angular client
    participant A as customer-auth-service
    C->>A: POST /api/v1/auth/refresh (cookie)
    A->>A: SHA-256 the presented token, look it up
    alt not found or expired
        A-->>C: 401, re-login required
    else already revoked and replaced
        A->>A: REUSE DETECTED - revoke the whole chain
        A-->>C: 401, all sessions ended
    else valid
        A->>A: issue new access + new refresh
        A->>A: old.replaced_by = new.id, old.revoked_at = now
        A-->>C: 200 + new access token and cookie
    end
```

Every refresh issues a **new** refresh token and retires the old one. A consumed token being
presented again means it was stolen — the legitimate client would already hold its replacement
— so the entire chain is revoked. This is what `replaced_by` and `revoked_at` are for.

## Sequence — logout

```mermaid
sequenceDiagram
    participant C as Angular client
    participant A as customer-auth-service
    C->>A: POST /api/v1/auth/logout
    A->>A: revoked_at = now on the refresh token
    A-->>C: 204 + clear cookie
```

**Honest limitation:** the access token stays valid until it expires, up to 15 minutes. That is
the price of stateless JWT validation with no per-request lookup. If immediate revocation is
ever required — dismissing an employee, say — add a `jti` denylist in Redis with a TTL equal to
the token's remaining lifetime, and have services check it. That reintroduces a Redis read per
request, which is why it is not the default.

## Sequence — permission-protected dashboard call

```mermaid
sequenceDiagram
    participant D as Angular dashboard
    participant G as api-gateway
    participant S as catalog-service
    D->>G: GET /api/v1/admin/products (Bearer)
    G->>G: verify signature vs INTERNAL JWKS
    G->>G: verify exp, iss, aud = ministore-dashboard
    G->>G: strip any client X-User-* headers
    G->>S: forward with the original token
    S->>S: verify signature, exp, iss, aud AGAIN
    S->>S: require product:read in perms
    alt permission missing
        S-->>D: 403 Forbidden
    else permission present
        S-->>D: 200 + products
    end
```

A customer token presented here fails at the gateway's **signature** check, because it was
signed with the customer key pair and the dashboard route trusts only the internal one. It never
reaches the audience check.

## A public path must not run the resource server — TASK-169

**`permitAll` governs authorization, not authentication**, and treating the two as one shipped a
live defect: the storefront answered **200 to an anonymous request and 401 to the same request
carrying a valid customer token.**

catalog-service had a single filter chain that listed `/api/v1/shop/**`, `/media/**` and
`/actuator/**` as `permitAll` and then attached `oauth2ResourceServer` to the whole chain. A
bearer token present on a permitAll path is therefore still **authenticated** — and this service
trusts only the internal issuer, so a storefront token failed verification and became a 401
**before authorization was ever consulted.** The client's `authInterceptor` attaches the access
token to every `/api/` request, so every signed-in shopper got a broken shop.

**The rule, which generalises past this one service:** a path that does not care who the caller is
must not try to find out. If a chain contains any path whose answer is the same for everyone, that
path belongs in its own chain with **no resource server at all** — not in a shared chain with
`permitAll`.

catalog-service now has two chains, the public one first by `@Order`, and the negative case is
asserted: `/api/v1/admin/products` with a customer token stays **401**. Measured across all eight
services with public paths, catalog was the only one affected; cart-service and address-service
accept a customer token on theirs, because both already trust the storefront issuer for their own
reasons.

Accepted cost: a storefront endpoint cannot see the caller's identity. None needs to today.
Reversal trigger: a shop endpoint that must vary by customer — personalised pricing is the obvious
one — at which point that path moves to a chain verifying the **storefront** issuer rather than
being folded back in beside the internal one.

**Why no test caught it, which is the part worth keeping.** The Angular specs use
`HttpTestingController` and never reach a real service. `CatalogTokenTest` proves that *bad*
tokens are refused, which is a different question from whether a *valid foreign* token is ignored
on a public path. And no page had ever been loaded against a running catalog-service with a
session (v11.58). The three together meant a 401 on the shop's main read path survived every
green suite.

## Consequences for other documents

- **`internal_refresh_tokens` is added** to `internal-identity-service`, mirroring the customer
  side. This took the count from the 33 approved in TASK-006 to 34, recorded in the Change Log.
  It has since reached 35; `database-design.md` holds the current total.
- **Token validation placement is now decided** — `architecture.md` and
  `service-communication.md` no longer mark it provisional.
- **Q-003 is resolved**, unblocking TASK-048.

## What is still open, and what has been decided since

This section previously listed three items and **all three pointed at phases that have since
completed without addressing them** (TASK-192 checked, rather than trusting the pointers).

### Decided: PayPal webhook authentication — done, not open

Provider callbacks arrive with neither token type and are verified by **provider signature**
instead. TASK-106 built `PayPalWebhookVerifier`, which **fails closed on every path**: no webhook
id, a missing or blank transmission header, an empty body, a non-SUCCESS answer from PayPal, an
unreachable PayPal.

**It is the only unauthenticated path in payment-service**, matched exactly rather than by
wildcard so nothing added later under `/paypal/` inherits the exception. **PayPal signs the exact
JSON text**, so the handler takes `@RequestBody String` — re-serialising a parsed `Map` gives a
document equal in meaning and different in bytes, and then nothing verifies with nothing to say
why.

The endpoint is **inert while `PAYPAL_WEBHOOK_ID` is blank**, which is the correct state for
something that moves money and cannot prove who is calling.

**Updated 2026-12-18:** a listener is registered and the id is set, so the verifier now calls
PayPal's `/v1/notifications/verify-webhook-signature` instead of short-circuiting. **Registering
one needed no deployment** -- PayPal does not check that the URL is reachable, measured with a
URL on RFC 2606's reserved `example.com`. What still needs a reachable URL is **delivery**. The
fail-closed behaviour is unchanged and is now measured rather than reasoned: PayPal answers
**HTTP 200 with `verification_status: FAILURE`** for a forged signature, so a verifier reading
the status rather than the field would accept every forgery.

### Decided: email verification is deliberately unbuilt

`email_verified` exists on `customer_credentials`, is set **false** at registration, and is
**read nowhere** — a grep across all eleven services finds the column, the field and the getter,
and no caller. The earlier note said "Phase 4 decides whether an unverified customer may check
out"; Phase 4 completed and did not.

**Deciding it now: it stays unbuilt, and the reason is sharper than scope.** Nothing sets
`email_verified` to true, so **a checkout gate on it today would refuse every customer** — not
degrade, refuse. Enforcing it needs a verification-token table, an endpoint, an email template
and a resend path, which is a feature rather than a flag.

Accepted cost: an unverified address can place an order, so a typo means an order whose
notifications go nowhere — and **notification-service's retry is "the row is still there"
(v11.88), so FAILED rows accumulate quietly** while the in-app notifications carry on working.

Reversal trigger: a real sending domain with a bounce problem, or any requirement to email
something a customer must act on. The column is already there, so the migration cost is zero.

### Still open: key rotation, and now with the cost measured

Signing keys are PEM files, mounted read-only from a Secret. The earlier note deferred the
cadence to "the deployment work in Phase 16–17"; **both phases are complete and neither addressed
it**, so it is recorded here honestly instead of pointed elsewhere again.

**Rotation today is a hard cutover, because nothing verifies against more than one key.** v3.6
rejected JWKS deliberately — no service exposes one, public keys are not secrets, and a JWKS
advertising a `kid` different from the thumbprint-derived one `NimbusJwtEncoder` already stamps
would fail verification outright. The consequence follows from the lifetimes above:

| Key | What a rotation costs | Why |
|---|---|---|
| Internal | One refresh cycle | The access token lives 15 minutes and the refresh token 12 hours, so a staff session recovers by itself |
| **Customer** | **Every shopper signed out** | The refresh token lives **30 days**, and all of them were signed with the old key |

So the honest position is: **rotating the customer key is a user-visible event, not a maintenance
task**, and that is the thing to fix before choosing a cadence.

Reversal trigger, and the actual next step: **multi-key verification keyed on `kid`** — a decoder
holding the previous public key alongside the current one, so a rotation drains rather than cuts.
That is a change to the nine resource-server chains, not a cadence, and until it exists any
cadence chosen would be a number nobody could follow.
