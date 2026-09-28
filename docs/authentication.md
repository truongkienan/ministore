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

## Consequences for other documents

- **`internal_refresh_tokens` is added** to `internal-identity-service`, mirroring the customer
  side. This took the count from the 33 approved in TASK-006 to 34, recorded in the Change Log.
  It has since reached 35; `database-design.md` holds the current total.
- **Token validation placement is now decided** — `architecture.md` and
  `service-communication.md` no longer mark it provisional.
- **Q-003 is resolved**, unblocking TASK-048.

## Open, not decided here

- **Key rotation cadence and JWKS cache TTL.** Signing keys must rotate; how often, and how long
  services may cache a public key, belongs with the deployment work in Phase 16–17.
- **Email verification.** `email_verified` exists on `customer_credentials` but nothing yet
  enforces it. Phase 4 decides whether an unverified customer may check out.
- **PayPal webhook authentication.** Provider callbacks arrive without either token type and are
  verified by provider signature instead. Specified in TASK-104.
