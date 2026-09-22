# MiniStore

An e-commerce system built with Java 17, Spring Boot microservices, and two Angular
applications — a customer storefront and an internal dashboard.

This is a learning project built one task at a time, with every architectural decision written
down before any code was implemented.

## Status

**Phase 0 complete** — the full design exists in [`docs/`](docs/README.md).
**Phase 2 in progress** — repository structure and the build.

No service is running yet. What exists today is the design, the Maven build, and the shared
`common` module.

## What it is

| | |
|---|---|
| Services | Eleven, each owning its own data |
| Datastores | PostgreSQL, MongoDB, Redis |
| Messaging | Kafka for state changes, gRPC on two hot paths, REST elsewhere |
| Payments | PayPal and Cash on Delivery |
| Frontend | Two Angular apps, built from the templates in `template/` |

## Getting started

Requires **JDK 17** and **Docker Desktop**. Nothing else — the Maven wrapper handles Maven.

```bash
git clone https://github.com/truongkienan/ministore.git
cd ministore
./mvnw clean install