# MiniStore — Architecture
| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-19 |
| Covers | TASK-002 — service decomposition |

## Services

Baseline decomposition, finalized per TASK-002.

| Service | Responsibility | Explicitly does NOT |
|---|---|---|
| `api-gateway` | Single entry point for both Angular apps. Routes requests, validates tokens, applies CORS, rate limiting, and correlation IDs. | Own any business data, hold business logic, or talk to a database. |
| `customer-auth-service` | Storefront account credentials: registration, login/logout, password hashing, JWT issuance and refresh. | Store profile or address data. Issue any token accepted by the dashboard. |
| `internal-identity-service` | Employee accounts, roles, permissions, role assignment, RBAC enforcement data. Issues dashboard tokens only. | Share tables, users, or token audience with customer accounts. |
| `customer-service` | Customer profile and addresses, plus the country/province/district/ward reference hierarchy. | Authenticate anyone or store credentials. |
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

## Open, not decided here

- **Optional services.** `review-service`, `shipping-service`, `promotion-service`,
  `search-service`, `configuration-service` are deferred to TASK-003, blocked on Q-001.
  The table above is the baseline, not the final service list. Product reviews are a stated
  functional requirement and currently have no owning service.
- **Where tokens are validated.** The `api-gateway` row assumes gateway-side validation with
  claims forwarded downstream. The alternative is each service validating independently.
  Confirm or revise in TASK-007 — treat it as provisional until then.
- **Wishlist durability.** `cart-service` owns carts and wishlists, which have very different
  lifetimes. Carts may expire; wishlists must not. If TASK-083 / Q-006 selects Redis with TTL
  for carts, wishlists require a separate durable store within the same service.