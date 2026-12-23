# MiniStore — Local Development

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-23 |
| Covers | TASK-035 — verified startup and smoke-test procedure |

Every command below was run on Windows 11 with Git Bash and verified.

## Prerequisites

| Tool | Verified with | Notes |
|---|---|---|
| JDK 17 | `java -version` → 17.0.12 | `JAVA_HOME` must point at the JDK 17 directory |
| Docker Desktop | `docker ps` | Not `docker --version` — that works while the engine is stopped |
| Git | `git --version` | |

Maven is not required — the repository ships the wrapper.

**Check `JAVA_HOME`, not just `PATH`.** Maven and IntelliJ read `JAVA_HOME`; `java -version` reads
`PATH`. They can disagree, and a build then silently targets the wrong JDK.

## First-time setup

```bash
cp infra/.env.example infra/.env
```

Edit `infra/.env` and replace every `replace-me` with a **distinct** value. Identical passwords
defeat the per-service database users described in `database-design.md`.

## Starting the stack

```bash
cd infra && docker compose up -d
```

Wait for every container to report healthy:

```bash
docker compose ps
```

Kafka takes 30–60 seconds; the others are quicker.

**Kafka UI does not start with that command.** It sits behind a Compose profile so it costs
nothing when unused:

```bash
docker compose --profile tools up -d
```

## Ports

| Service | Host port | Notes |
|---|---|---|
| PostgreSQL | 5432 | |
| MongoDB | 27017 | notification-service only — the project's one MongoDB consumer (TASK-111) |
| `redis-cache` | 6379 | `allkeys-lru`, no persistence |
| `redis-state` | 6380 | `noeviction`, AOF — carts live here |
| Kafka | 9092 | external listener |
| Kafka UI | 8081 | profile `tools` |
| MailHog | 8025 | the local mail catcher; nothing leaves the machine (TASK-114) |
| `api-gateway` | 8090 | |
| `customer-auth-service` | 8091 | |
| `internal-identity-service` | 8092 | |
| `address-service` | 8093 | |
| `catalog-service` | 8094 | gRPC on **9094** |
| `inventory-service` | 8095 | gRPC on **9095** |
| `customer-service` | 8096 | |
| `cart-service` | 8097 | |
| `order-service` | 8098 | |
| `payment-service` | 8099 | |
| `notification-service` | **8100** | the eleventh service (TASK-110); 8090–8099 were full |
| `client` (Angular) | 4200 | |
| `dashboard` (Angular) | 4201 | |

**Port 8080 is unavailable on this machine** — Jenkins holds it permanently. That is why Kafka UI
uses 8081 and the gateway uses 8090, rather than their conventional defaults.

**A port is written by hand in four places** and `ServicePortTest` plus `DockerfileConsistencyTest`
compare them: the service's `application.yml` default, `start-all.sh`'s `SERVICES` array, the
parent pom's module list, and the Dockerfile's `EXPOSE`. **Two services on one port is loud; the
four files disagreeing is quiet** — a yaml defaulting elsewhere makes the launcher call a healthy
service dead, and a wrong `EXPOSE` publishes or probes a port nothing listens on while the service
inside is perfectly healthy. The **gRPC ports are covered only by the Dockerfile guard**:
`start-all.sh` waits on HTTP health alone, so 9094 and 9095 are invisible to it.

## Three ways to run this, and when each is right

| Mode | Command | When |
|---|---|---|
| **Services on the host** | `./start-all.sh` | Normal development: fast restarts, a debugger attaches, one service at a time |
| **Everything in containers** | `docker compose -f infra/docker-compose.yml -f infra/docker-compose.app.yml up -d --build` | Checking that the containerised topology works — service names, health gates, startup ordering (TASK-166, TASK-167) |
| **Kubernetes** | `kubectl apply -k deploy/k8s/overlays/local` | Checking the manifests. **The stack reaches Ready and cannot be sustained on this node** (corrected 2026-12-23; v14.29 measured 19/19 pods Ready, then liveness restarts under CPU contention) — see `docs/deployment.md` |

**Both Compose files are required and the order matters**: the infrastructure file joins the named
`ministore` network, and the app file's explicit topology must win over a developer's
localhost-shaped `.env`. `env_file` is read **before** `environment`, which is what makes the same
`.env` work unchanged in both modes.

**Three values are right on the host and wrong inside the network** (v13.0), each failing quietly:
`KAFKA_BOOTSTRAP_SERVERS` must be `kafka:29092` — the **internal** listener, because a client on
`kafka:9092` **connects**, is handed metadata pointing at `localhost:9092`, and then cannot reach
the broker, so the handshake succeeds and every produce and consume fails; a containerised
redis-state client needs **6379**, not the 6380 host mapping; and the frontends build from
`../frontend/<app>`, because the root `.dockerignore` excludes `frontend/`.


**THE CONTAINERISED COLD START IS VERIFIED, AND ITS ONE PREREQUISITE IS FREE RAM (2026-12-23).**
`up -d --wait` brought **19 of 19 containers to healthy in 2 minutes 58 seconds with zero
restarts**. It had failed three times before that (Change Log v13.2, v13.3) and **not once because
a health check failed** — each died with the Docker engine answering **502 while Compose polled
container state**. The cause was the host, measured twice: v14.20 found it at **1.3 GB free** with
`vmmemWSL` holding 5.2 GB, and on 2026-12-23 it was at **3,171 MB free**. Both times
**`wsl --shutdown` reclaimed it** — to 7.1 GB and 6,555 MB respectively — and the second time the
cold start then passed first try.

So if a cold start hangs or the engine starts answering 502, **check free memory before suspecting
the compose files**. On this host, with nothing else running, the nineteen containers want roughly
6 GB. `wsl --shutdown` is safe here: `docker-desktop` is the only distro, and Docker Desktop
restarts its backend on the next `docker` command.

**And when checking whether it worked, filter on the right project name.** `docker ps --filter
label=com.docker.compose.project=infra` returns **nothing** while all nineteen run: the project is
**`ministore`**, not the `infra/` directory the files live in. A filter that matches nothing is
indistinguishable from a stack that is not there.

## Reading the API

`OPENAPI_ENABLED=false` by default in every service (TASK-191). Set it true in `infra/.env` and
the aggregated picker is at **http://localhost:8090/swagger-ui.html**, listing all eleven specs.
It is off by default because `/v3/api-docs` publishes the whole API shape, admin endpoints
included.

## Running a service

```bash
./mvnw clean install
```

```bash
./mvnw -pl services/api-gateway spring-boot:run
```

`-pl` builds and runs one module. The gateway then answers on `http://localhost:8090`.

## Smoke tests

All verified. Passwords come from your `infra/.env`.

### Host → infrastructure

```bash
docker exec ministore-postgres psql -U ministore_admin -d postgres -c "\l"
```

Nine `ministore_*` databases, each with a distinct owner.

```bash
curl -s http://localhost:8090/actuator/health
```

`{"status":"UP"}`.

```bash
curl -i -H "X-Correlation-Id: smoke-1" http://localhost:8090/api/v1/shop/products
```

A 404 whose body is the shared `ErrorResponse` shape, with `correlationId` and the
`X-Correlation-Id` response header both reading `smoke-1`.

### Container → infrastructure

This proves the path a containerized service will use in Phase 16. A throwaway container joins
the Compose network and resolves each service **by name**, with no registry — the TASK-033
decision working in practice.

```bash
docker run --rm --network ministore_default postgres:17-alpine \
  psql "postgresql://order_user:PASSWORD@postgres:5432/ministore_order" -c "SELECT current_database()"
```

```bash
docker run --rm --network ministore_default mongo:8 \
  mongosh "mongodb://notification_user:PASSWORD@mongo:27017/ministore_notification?authSource=ministore_notification" \
  --quiet --eval "db.notifications.countDocuments()"
```

```bash
docker run --rm --network ministore_default redis:8-alpine redis-cli -h redis-cache -a PASSWORD --no-auth-warning PING
```

```bash
docker run --rm --network ministore_default redis:8-alpine redis-cli -h redis-state -a PASSWORD --no-auth-warning PING
```

```bash
docker run --rm --network ministore_default apache/kafka:4.0.0 \
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:29092 --list
```

Expected: the database name, `0`, `PONG`, `PONG`, and `__consumer_offsets`.

### Isolation checks

These are the guarantees, and each error **is** the pass condition.

```bash
docker exec ministore-postgres psql "postgresql://order_user:PASSWORD@postgres:5432/ministore_catalog" -c "SELECT 1"
```
→ `FATAL: permission denied for database "ministore_catalog"`

```bash
docker exec ministore-redis-cache redis-cli PING
```
→ `NOAUTH Authentication required.`

## Things that will catch you out

**`docker exec` with container paths fails in Git Bash.** MSYS rewrites `/opt/kafka/...` into
`C:/Program Files/Git/opt/kafka/...`. Prefix the command:

```bash
MSYS_NO_PATHCONV=1 docker exec ministore-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:29092 --list
```

Or `export MSYS_NO_PATHCONV=1` once per terminal. Connection URIs are unaffected — only absolute
paths are rewritten.

**MongoDB needs `?authSource=`.** `notification_user` is defined inside
`ministore_notification`, so that is its authentication database. Without the parameter the
driver authenticates against `admin`, the user is not there, and you get `Authentication failed`
— which reads like a wrong password.

**Init scripts run only once.** PostgreSQL and MongoDB execute
`/docker-entrypoint-initdb.d/` only when the data volume is empty. After changing an init script
or a password in `.env`:

```bash
docker compose down -v && docker compose up -d
```

`-v` deletes the volumes. There is no data worth keeping during development.

**`redis-state` must never be confused with `redis-cache`.** Carts live in `redis-state` on port
6380. Writing them to 6379 means they are silently evicted under memory pressure.

## Stopping

```bash
docker compose down
```

Keeps the volumes. Add `-v` only when you intend to lose the data.
