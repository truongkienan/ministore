# MiniStore — Architecture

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