# MiniStore — Database Design

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-19 |
| Covers | TASK-005 — database ownership map |

## Ownership

Every table has exactly one owning service. No service reads another service's database —
not for joins, not for reports, not for convenience. Cross-service data is obtained through
the owner's API or through Kafka events.

| Service | Engine | Owns |
|---|---|---|
| `api-gateway` | — | Nothing. Owning data would make it a business service. |
| `customer-auth-service` | PostgreSQL | `customer_credentials`, `refresh_tokens`, `outbox_events` |
| `internal-identity-service` | PostgreSQL | `internal_users`, `roles`, `permissions`, `internal_user_roles`, `role_permissions`, `audit_logs`, `outbox_events` |
| `customer-service` | PostgreSQL | `customers`, `customer_addresses`, `outbox_events` |
| `address-service` | PostgreSQL | `countries`, `provinces`, `districts`, `wards` |
| `catalog-service` | PostgreSQL | `categories`, `products`, `product_categories`, `units`, `product_images`, `product_variants`, `outbox_events` |
| `inventory-service` | PostgreSQL | `inventories`, `inventory_transactions`, `warehouses`, `outbox_events` |
| `cart-service` | Redis **and** PostgreSQL | Redis: `carts`, `cart_items` — PostgreSQL: `wishlists`, `wishlist_items` |
| `order-service` | PostgreSQL | `orders`, `order_items`, `order_status_history`, `outbox_events` |
| `payment-service` | PostgreSQL | `payments`, `payment_transactions`, `payment_methods`, `outbox_events` |
| `notification-service` | MongoDB | `notifications` |

All 33 tables from TASK-006 are assigned. No table appears twice.

## Engine decisions

- **PostgreSQL is the default.** Orders, payments, and inventory need real transactions;
  RBAC is inherently a join problem. Choosing anything else needs a reason.
- **Catalog: PostgreSQL with JSONB** (Q-005). Products have a stable relational core that
  benefits from joins to categories and units, while variant attributes are genuinely
  schemaless. JSONB with a GIN index gives both in one engine and one transaction model.
- **Carts: Redis; wishlists: PostgreSQL** (Q-006). Carts are the highest-write data in the
  system and are disposable — Redis TTL fits exactly. Wishlists are long-lived and must never
  expire. `cart-service` therefore runs two connection pools; this is deliberate, because the
  two datasets have opposite durability requirements.
- **Notifications: MongoDB.** Payload shape varies per notification type, volume is high,
  and nothing joins against it.

## `outbox_events` is per service, not shared

Each publishing service owns its own `outbox_events` table **inside its own database**. The
outbox pattern works by writing the business row and the event in a single local transaction.
A shared outbox database would reintroduce the dual-write problem the pattern exists to solve.

`address-service` and `notification-service` have no outbox: the first is read-mostly
reference data, the second only consumes events.

## Consequence of a separate address-service (Q-004)

`customer_addresses` lives in `customer-service`; the hierarchy lives in `address-service`.
They are different databases, so **`customer_addresses` cannot have a foreign key to `wards`**.

Instead:

- store `ward_id` as a plain column with no FK constraint
- validate it by calling `address-service` when the address is written, not when it is read
- denormalize `ward_name`, `district_name`, `province_name`, `country_name` alongside it

Referential integrity becomes the application's responsibility rather than the database's.
That is the price of the separate service, accepted knowingly.

`order-service` is unaffected: it snapshots the fully resolved address as text at checkout and
never queries either service afterwards.