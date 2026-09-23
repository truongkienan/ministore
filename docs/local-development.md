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
| MongoDB | 27017 | |
| `redis-cache` | 6379 | `allkeys-lru`, no persistence |
| `redis-state` | 6380 | `noeviction`, AOF — carts live here |
| Kafka | 9092 | external listener |
| Kafka UI | 8081 | profile `tools` |
| `api-gateway` | 8090 | run from the host, not a container |

**Port 8080 is unavailable on this machine** — Jenkins holds it permanently. That is why Kafka UI
uses 8081 and the gateway uses 8090, rather than their conventional defaults. Services added
later should take 8091 onward.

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
