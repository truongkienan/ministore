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
```

On Windows use `mvnw.cmd` instead of `./mvnw`.

That builds every module currently registered in the aggregator POM. Services are uncommented
in the root `pom.xml` as each one is created.

## Layout

```
services/      one folder per microservice, plus the shared common module
frontend/      client (storefront) and dashboard Angular apps
infra/         docker-compose and local init scripts
deploy/        k8s manifests and nginx config
docs/          all design documentation
template/      the source HTML/SCSS templates — reference only, never edited
```

## Documentation

Start with [`docs/README.md`](docs/README.md) — it gives a reading order and says which document
answers which question.

| Document | Answers |
|---|---|
| [architecture.md](docs/architecture.md) | Which services exist and what each is responsible for |
| [database-design.md](docs/database-design.md) | Who owns which table, on which engine |
| [service-communication.md](docs/service-communication.md) | Who calls whom, over REST, gRPC or Kafka |
| [authentication.md](docs/authentication.md) | How customers and employees log in, kept separate |
| [kafka-events.md](docs/kafka-events.md) | Every event, payload, and consumer |
| [distributed-transactions.md](docs/distributed-transactions.md) | What happens when checkout fails halfway |
| [caching.md](docs/caching.md) | What Redis holds, and what must never be cached |
| [coding-conventions.md](docs/coding-conventions.md) | Naming and formatting rules |
| [common-module.md](docs/common-module.md) | What may and may not go in the shared module |
| [configuration.md](docs/configuration.md) | How secrets and config reach each process |
| [local-development.md](docs/local-development.md) | Running the stack on your machine |
| [api-design.md](docs/api-design.md) | REST endpoint catalogue |
| [docker.md](docs/docker.md) | Container builds and Compose |
| [kubernetes.md](docs/kubernetes.md) | Cluster deployment |
| [testing.md](docs/testing.md) | Test strategy across all levels |
| [deployment.md](docs/deployment.md) | Release process |

The last five are placeholders, filled in by their own tasks.

## Planning

`implementation_plan.md` and `task_list.md` are the source of truth for what gets built and in
what order. Both are append-only: nothing is rewritten, and changes are recorded in the Change
Log at the bottom of `task_list.md`.
