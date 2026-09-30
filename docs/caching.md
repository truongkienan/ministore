# MiniStore — Caching Strategy

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-21 |
| Covers | TASK-009 — what Redis caches, key naming, TTLs, invalidation, and what must never be cached |

## Two Redis deployments, not one

| Instance | Holds | `maxmemory-policy` | Evicting is |
|---|---|---|---|
| `redis-cache` | Everything in this document | `allkeys-lru` | **correct** — a dropped entry is refetched |
| `redis-state` | Carts and cart items (`cart-service`) | `noeviction` | **data loss** — a dropped cart is gone |

The two workloads want opposite behaviour under memory pressure, and Redis applies
`maxmemory-policy` per **instance**. A shared instance cannot tell a disposable cache entry from
a customer's cart, so a busy catalog cache would silently evict carts during a traffic spike —
the worst possible moment.

Separate logical databases (`SELECT 0` / `SELECT 1`) do **not** solve this: `maxmemory` and the
eviction policy are per-instance, not per-database.

## Key naming

```
{service}:{entity}:{identifier}[:{qualifier}]
```

Lowercase, colon-separated. The service prefix means no two services can collide even if they
ever share an instance, and `SCAN` with a prefix can inspect or purge one service's keys.

## What is cached

| Key | Contents | TTL | Invalidated by |
|---|---|---|---|
| `catalog:product:{slug}` | Product detail with variants and images | 1 h | `ProductUpdated` |
| `catalog:category:tree` | Full category tree for the nav menu | 6 h | Direct eviction on category write — see below |
| `catalog:listing:{categorySlug}:{currency}:{page}:{sort}` | One page of a product listing | 15 min | `ProductCreated`, `ProductUpdated` |
| `address:provinces:{countryCode}` | Province list for the checkout dropdown | 30 d | Manual — reference data |
| `address:wards:{provinceCode}` | Ward list | 30 d | Manual |
| `authz:perms:{internalUserId}` | Effective permission set | 15 min | Role or grant change |
| `authz:jwks:{issuer}` | Issuer public keys | 10 min | Key rotation |

The listing key carries `{currency}` because the storefront shows one currency at a time
(TASK-196). Without it, a shopper browsing in USD could be served a cached page of VND products.

The address hierarchy gets a 30-day TTL because administrative boundaries change roughly never,
and a stale ward name for a day is harmless — the code is what matters and it does not change.

`authz:perms` is the effective-permissions join from `database-design.md`. Running it on every
protected dashboard request would be three joins per call; running it at login and on change is
the reason `authentication.md` can put permissions in the token at all.

## Invalidation

**Event-driven, with a TTL as a safety net.** Neither alone is sufficient.

| Trigger | Action |
|---|---|
| `ProductUpdated` | `DEL catalog:product:{slug}` and the listing keys for its categories |
| `ProductCreated` | `DEL` the listing keys for its categories |
| Role assigned or revoked | `DEL authz:perms:{internalUserId}` |
| Role's permissions changed | `DEL authz:perms:*` for every holder of that role |
| Category written (not an event) | `DEL catalog:category:tree` directly — see the section below |

The TTL is not redundant. If a consumer is down when the event passes, or a code path forgets to
evict, the TTL bounds how long the staleness can last. Events give correctness; TTLs give
resilience against the event machinery itself failing.

**Evict, never update.** On a write, delete the key and let the next read repopulate it.
Updating in place races: two concurrent writers can interleave so the cache ends up holding the
older value while the database holds the newer one. A delete has no such ordering hazard.

### Cache-aside

```
read:   GET key -> hit?  return
                -> miss? read DB, SET with TTL, return
write:  write DB (committed) -> DEL key
```

Delete **after** the database commit, never before — deleting first opens a window where a
concurrent reader repopulates the cache from the pre-commit state.

### Stampede protection

When a hot key expires, every concurrent request misses at once and they all hit the database
together. Two mitigations, both cheap:

- **TTL jitter** — add a random ±10% so keys sharing a TTL do not expire in lockstep
- **Per-key lock** — the first miss takes a short Redis lock and repopulates; others wait briefly
  and read the fresh value

Jitter alone is enough for the catalog. The lock matters only if a single key is hot enough that
one stampede hurts.

## What must never be cached

| Never cached | Why |
|---|---|
| **The price used at checkout** | The cart may *display* a cached price, but `order-service` reads live prices when the order is created. A cached price becomes a customer charged one amount and shown another. |
| **Stock counts used for reservation** | The shop page may show slightly stale availability. The reservation at saga step 3 reads live with optimistic locking. Reserving against a cached count oversells. |
| **Payment state** | Always read from `payments`. A cached "not yet paid" during a retry causes a double charge. |
| **Authorization *decisions*** | The permission *set* is cached; the decision "may this user do this?" is computed per request. Caching decisions means a revoked permission still opens an endpoint. |
| **Order status** | Customers refresh this exactly when it is changing. Cached status is how a paid order still reads PENDING. |

The distinction in the fourth row is the one most often lost: caching *inputs* is safe, caching
*conclusions* is not.

## Refresh tokens are not cached

TASK-009's original description lists "refresh/session tokens" among cache candidates. TASK-007
superseded that: refresh tokens live in PostgreSQL (`refresh_tokens`,
`internal_refresh_tokens`), because they must be revocable, auditable, and durable across a
Redis restart.

The one token-related thing Redis may hold is the optional `jti` denylist described in
`authentication.md` — short-lived entries whose TTL equals the access token's remaining
lifetime, used only if immediate revocation is ever required. It is not enabled by default.

## Category tree — direct eviction, not an event

`catalog:category:tree` is invalidated by `catalog-service` deleting the key directly when it
writes a category, after the database commit. Not by a Kafka event.

This is the one place where the event-driven rule above does **not** apply, and the reason is
worth stating plainly. Every other invalidation trigger corresponds to an event that already
exists for another purpose — `inventory-service` consumes `ProductUpdated` whether or not a
cache is involved. A category event would have exactly one consumer: the service that produced
it. Publishing to Kafka so you can consume your own message and delete your own key is ceremony,
not architecture.

Redis is shared across `catalog-service` replicas, so a single `DEL` from the writing instance
reaches every reader. The multi-instance concern that would justify an event does not arise.

*(An earlier draft of this document leaned toward adding `CategoryCreated` / `CategoryUpdated`
to `product-events` for consistency. TASK-011 rejected that: surface consistency is not worth a
producer with no independent reader.)*

## Open, not decided here

- **Redis memory limits and persistence — decided.** `redis-cache` runs `maxmemory 256mb` with
  `allkeys-lru`; `redis-state` has no memory limit and `noeviction`. TASK-028 settled
  persistence: `redis-state` uses AOF with `appendfsync everysec`, so a crash loses at most one
  second of cart edits. `redis-cache` has no persistence at all — its contents are disposable,
  and skipping it makes restarts instant.
- **Cache metrics.** Hit rate per key class is what tells you whether a TTL is right. Wiring it
  up belongs with observability work, not the design.

### Manual invalidation — the address hierarchy

`address:provinces:{countryCode}` and `address:wards:{provinceCode}` have no event to
invalidate them, because nothing in the system changes administrative boundaries. They
change when a government reorganisation is loaded as a migration, which is a deliberate
act by an operator — so the cache is cleared deliberately too.

After seeding or re-seeding the hierarchy:

    redis-cli -h localhost -p 6379 -a "$REDIS_CACHE_PASSWORD" --scan --pattern 'address:*' | \
      xargs -r redis-cli -h localhost -p 6379 -a "$REDIS_CACHE_PASSWORD" DEL

`--scan` rather than `KEYS` because `KEYS` blocks the server while it walks the keyspace.
At this key count it would not matter, but the habit does.

**An empty list is cached like any other value.** Calling a lookup before the hierarchy is
seeded stores `[]` for thirty days, and seeding afterwards will not change what callers
see until the keys above are deleted. This is the single most likely way to be confused by
this cache, and it is a consequence of the thirty-day TTL being correct for data that
otherwise never changes.

Null is not cached — `disableCachingNullValues()` — and a 404 for an unknown parent is
thrown rather than returned, so failures never enter the cache.