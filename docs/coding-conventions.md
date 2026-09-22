# MiniStore — Coding Conventions

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-22 |
| Covers | TASK-024 |

Most of this records decisions already made elsewhere. Where a rule has a home document, it is
named — that document stays authoritative.

## Formatting

Enforced by `.editorconfig` at the repository root, which IntelliJ reads natively.

| Setting | Value |
|---|---|
| Indentation | 4 spaces for Java, 2 for XML/YAML/JSON/TS/HTML/SCSS |
| Line length | 120 |
| Encoding | UTF-8 |
| Line endings | LF, except `.cmd` and `.bat` |
| Wildcard imports | Never — thresholds set to 999 |

## Java

| Element | Convention | Example |
|---|---|---|
| Package | `com.ministore.<service>` | `com.ministore.catalog` |
| Shared module | `com.ministore.common.<area>` | `com.ministore.common.web` |
| Class | PascalCase, noun | `ProductService` |
| Interface | PascalCase, no `I` prefix | `ProductRepository` |
| Method | camelCase, verb first | `findBySlug` |
| Constant | UPPER_SNAKE | `MAX_CART_ITEMS` |
| Test | `<ClassUnderTest>Test` | `ProductServiceTest` |

Sub-packages within a service: `web`, `service`, `repository`, `domain`, `config`, `event`.

## REST

Base path: `/api/v1`, then the audience, then plural resource nouns.

| Audience | Prefix | Example |
|---|---|---|
| Storefront | `/api/v1/shop` | `/api/v1/shop/products/{slug}` |
| Dashboard | `/api/v1/admin` | `/api/v1/admin/products/{id}` |
| Authentication | `/api/v1/auth` | `/api/v1/auth/login` |

- Plural nouns, never verbs — `/products`, not `/getProducts`
- kebab-case for multi-word segments — `/order-items`
- The HTTP method is the verb: `GET`, `POST`, `PUT`, `PATCH`, `DELETE`
- Version segment is fixed now so a breaking change can run `v1` and `v2` side by side

Error codes are UPPER_SNAKE and stable — clients may branch on them. `VALIDATION_FAILED`,
`RESOURCE_NOT_FOUND`, `INTERNAL_ERROR`. See `common-module.md`.

## Database

Authoritative document: `database-design.md`.

| Element | Convention | Example |
|---|---|---|
| Table | snake_case, plural | `order_items` |
| Column | snake_case, singular | `unit_price` |
| Primary key | `id` | |
| Foreign key | `<singular_table>_id` | `product_id` |
| Join table | both tables, alphabetical | `role_permissions` |
| Index | `idx_<table>_<columns>` | `idx_orders_customer_id` |
| Unique constraint | `uq_<table>_<columns>` | `uq_products_slug` |
| Timestamps | `TIMESTAMPTZ`, UTC | `created_at`, `updated_at` |
| Money | `NUMERIC(19,4)` | never float |

## Kafka

Authoritative document: `kafka-events.md`.

| Element | Convention | Example |
|---|---|---|
| Topic | `<aggregate>-events`, lowercase | `order-events` |
| Retry topic | `<topic>.retry.<delay>` | `order-events.retry.5m` |
| Dead letter | `<topic>.dlt` | `order-events.dlt` |
| Consumer group | `<service>.<topic>` | `inventory-service.order-events` |
| Event type | PascalCase, past tense | `OrderConfirmed` |
| Payload field | camelCase | `orderNumber` |

Past tense is not cosmetic: an event records something that already happened. `OrderConfirm`
would be a command, which is a different thing with different delivery semantics.

## Redis

Authoritative document: `caching.md`.

Pattern: `{service}:{entity}:{identifier}[:{qualifier}]`, lowercase, colon-separated.

## Git

- Branches: `feature/task-<nnn>-<short-description>`
- Commit subject: `TASK-<nnn>: <imperative summary>`, no trailing period
- Body explains **why**, not what — the diff already shows what
- `main` is protected; everything arrives through a pull request