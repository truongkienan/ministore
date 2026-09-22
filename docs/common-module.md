# The `common` module — what belongs in it

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-22 |
| Covers | TASK-023 |

`services/common` is shared **infrastructure**, not a shared **domain**. It holds the
cross-cutting plumbing every service needs and that has nothing to do with what the business
does.

## The test

> If adding something here would force two services to deploy together, it does not belong here.

`ErrorResponse` changing shape affects how every service *reports* a failure. `Order` changing
shape affects what `order-service` *is*. The first is infrastructure; the second is domain.

## May live here

- The error response DTO and its field-error shape
- Base exception types — `BusinessException` and its subclasses
- The `@RestControllerAdvice` that turns exceptions into responses
- The correlation-ID filter and its accessor
- Helpers that read the authenticated caller out of the `SecurityContext`
- Constants that are genuinely global, such as the correlation-ID header name

## Must never live here

- **Business entities.** No `Order`, `Product`, `Customer`, `Payment` — no JPA entity of any
  kind. Two services sharing a domain class are one service with extra network calls.
- **Request or response DTOs for a specific API.** `CreateOrderRequest` belongs to
  `order-service`. If another service needs that shape, it is a client model belonging to the
  caller, not a shared type.
- **Kafka event payload classes.** Tempting, and wrong. A shared payload class means producer
  and consumer must upgrade together, which defeats the point of events. `kafka-events.md`
  defines the JSON contract; each service maps it to its own class.
- **Repositories, services, or anything touching a database.** `common` owns no data.
- **Utility grab-bags.** No `CommonUtils`, no `Helper`. A class with no single reason to exist
  attracts everything.

## Why the bans are strict

The failure is gradual, never a single bad decision. Someone puts `OrderStatus` in `common`
because two services read it. Then `OrderDto`, because it is "basically the same". Six months
later, changing an order field means rebuilding and redeploying every service at once — a
distributed monolith, carrying all the operational cost of microservices and none of the
independence.

The moment to say no is the first shared enum.

## Adding something

Ask: *does this describe how services communicate, or what the business does?*

The first may live here. The second belongs to exactly one service. If the answer is unclear,
it is the second.