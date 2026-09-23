# MiniStore — Configuration and Secrets

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-09-23 |
| Covers | TASK-031 |

## The rule

No credential, connection string, host, port, or key is ever written into a committed file.
Everything reaches a process through an environment variable or Spring configuration.

This is not a guideline. A secret committed once is in git history permanently, and rotating it
does not remove it.

## How it works locally

| File | Committed | Holds |
|---|---|---|
| `infra/.env.example` | **yes** | Every variable name, with placeholder values |
| `infra/.env` | **no** — git-ignored | The real local values |

`docker compose` reads `.env` from its own directory automatically, so no `--env-file` flag is
needed provided you run it from `infra/`.

Setup for a fresh clone:

```bash
cp infra/.env.example infra/.env
```

Then replace every `replace-me`. Use distinct values per service — identical passwords defeat
the per-service database users described in `database-design.md`.

## The $ versus $$ distinction

In `docker-compose.yml`:

| Form | Expanded by | Use for |
|---|---|---|
| `${VAR}` | Compose, from `.env`, before the container starts | Values you supply |
| `$${VAR}` | The container's own shell, at runtime | Values the image sets itself |

Healthchecks use the double form because the variable must resolve inside the running
container. Getting this backwards produces a healthcheck that silently passes an empty string.

## Verifying no secret has leaked

Every variable used by Compose must be documented in `.env.example`, and nothing more.
As of TASK-031: 25 used, 25 documented, no drift in either direction.

To confirm a real value never reached git:

```bash
git grep -l "$(grep '^ORDER_DB_PASSWORD' infra/.env | cut -d= -f2)" HEAD
```

Empty output means the password is absent from the committed tree.

## For services, from Phase 4 onward

Spring Boot reads environment variables natively — `${VAR}` in `application.yml` resolves from
the process environment. No extra library or configuration is needed.

```yaml
spring:
  datasource:
    url: ${ORDER_DB_URL}
    username: ${ORDER_DB_USER}
    password: ${ORDER_DB_PASSWORD}
```

**Never give a secret a default value.** `${ORDER_DB_PASSWORD:changeme}` looks harmless and is
not: if the variable is missing, Spring uses `changeme`, the service starts, and nothing
reports a problem. A deployment can run for weeks on a placeholder password.

Written without a default, a missing variable throws at startup and the service refuses to
run. That is the desired behaviour — a service that will not start is a visible problem; one
that starts with the wrong credentials is an invisible one.

Defaults are fine for values that are not secrets:

```yaml
server:
  port: ${SERVER_PORT:8090}
```

A wrong port is obvious in seconds. A wrong password is not.

Every new variable a service introduces must be added to `infra/.env.example` in the same
commit, so the documented set never falls behind what the stack actually needs.

## Production

Out of scope here, deliberately. Kubernetes Secrets, and how they are populated, is decided in
Phase 17 alongside Q-008.
