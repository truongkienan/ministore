# MiniStore — Docker

Per-service images, the naming and tagging scheme, and how the Compose files fit together.
Written by Phase 16: TASK-164 (service images), TASK-165 (frontend images), TASK-166 (the
full-system Compose file) and TASK-168 (naming, tagging and the registry).

## The images

Thirteen: eleven services and the two Angular applications. Each service owns its Dockerfile
at `services/<name>/Dockerfile`; each frontend owns one at `frontend/<app>/Dockerfile`.

| | services (×11) | frontends (×2) |
|---|---|---|
| build stage | `maven:3.9.16-eclipse-temurin-17` | `node:24-alpine` |
| runtime | `eclipse-temurin:17-jre-alpine` | `nginxinc/nginx-unprivileged:1.29-alpine` |
| runs as | uid `10001` | uid `101` |
| listens on | 8090–8100 | 8080 |
| build context | the repository root | `frontend/<app>` |

**The build context differs, and it is not a style choice.** The repository-root
`.dockerignore` excludes `frontend/` — no backend image needs 145 MB of it — so a root-context
frontend build fails with `"/frontend/client/package.json": not found` having transferred **2 B**
of context. Each frontend therefore builds from its own directory with its own `.dockerignore`.

`DockerfileConsistencyTest` and `FrontendImageConsistencyTest` guard the shapes; both run in the
ordinary Maven build with no Docker daemon. `docs/testing.md` records what each asserts and why
every one of those properties is *silently absent* rather than broken.

## Naming

```
ghcr.io/truongkienan/ministore/<service>:<tag>
```

**GHCR rather than Docker Hub.** The repository is already on GitHub, so `GITHUB_TOKEN`
authenticates a push with no secret to create, store or rotate — and a private repository's
packages are private by default, so image visibility matches repository visibility without
anybody choosing it. Docker Hub would need an account, an access token in repository secrets,
and a decision about visibility that nobody has been asked for.

**The consequence of that default, which is easy to miss:** image visibility follows the
repository's, so a cluster may or may not need an `imagePullSecret`, and `ImagePullBackOff` with
`401 Unauthorized` is what a missing one looks like — not a missing image.

**THE REPOSITORY BECAME PUBLIC ON 2026-12-17, SO THE PARAGRAPH ABOVE NOW CUTS THE OTHER WAY, AND
THIS IS RECORDED AS A QUESTION RATHER THAN AN ANSWER.** It was private when this was written, and
"these images are **private**, so a Kubernetes cluster needs an `imagePullSecret`" was the stated
consequence — which Phase 17 acted on, patching `imagePullSecrets: [ghcr-pull]` onto all thirteen
Deployments.

By the same rule, a public repository's packages are public and no pull secret is needed.
**MEASURED 2026-12-17, AND THIS PARAGRAPH SAID THE OPPOSITE UNTIL 2026-12-23.** It read "nothing
has ever been published, so which way GHCR actually resolves it has not been observed here" - true
when written and false from the moment TASK-168 published, which the status note 80 lines below
has recorded ever since. The file disagreed with itself for six days.

What was observed: `docker logout ghcr.io` first, then
`docker pull ghcr.io/truongkienan/ministore/catalog-service:2d12f5b` **succeeded ANONYMOUSLY**, and
a re-check against the registry API on 2026-12-18 returned tags `2d12f5b` and `main` with no
credential. **So the packages are public, and the consequence this paragraph described
conditionally has already happened**: the overlay's `imagePullSecrets` patch was dead weight naming
a secret nobody creates, and it is **removed** - verified by the built output carrying zero
occurrences of `imagePullSecrets`. A package's visibility is still settled at its FIRST publish
rather than tracked afterwards, so the advice to **verify at publish time** stands for the next
registry; it is no longer an open question for this one.

Accepted cost: the images are tied to this GitHub repository. Reversal trigger: publishing to a
second registry, or making the images public, both change `IMAGE_PREFIX` and nothing else — which
is the point of it being a variable.

## Tagging

| tag | when | mutable? |
|---|---|---|
| `<short-sha>` | every published build | **no** |
| `main` | builds from `main` | yes |
| `v<semver>` | builds from a `v*` git tag | no |
| `local` | a developer's `docker compose build` | never pushed |

**The short SHA is the primary tag, and the only one a deployment should name.** It is immutable
and traceable: given a running container you can get back to the exact commit, and nothing ever
overwrites it.

**There is deliberately no `latest`.** Two reasons, and the second is the one that bites:

1. It makes "which image is running?" unanswerable. `latest` is whatever was pushed most
   recently, so the question has no answer after the next build.
2. **Kubernetes treats it specially.** `imagePullPolicy` defaults to `Always` for `:latest` and
   `IfNotPresent` for every other tag — so a `latest` deployment re-pulls on every pod start and
   two nodes can end up running different code under one tag, while a pinned tag is cached and
   consistent. A moving tag and a rolling update are a bad combination: `kubectl rollout restart`
   on `:latest` silently changes what is deployed.

`main` exists only so a human can pull "the current one" without looking up a SHA. **Nothing
should deploy from it**, for reason 1.

> **AND SOMETHING DOES — TASK-219, raised 2026-12-18.** All thirteen manifests under
> `deploy/k8s/base/` name `<service>:main`, with `imagePullPolicy: IfNotPresent`, which is
> precisely the combination reason 2 describes and this paragraph forbids in its own words.
> **Latent rather than active**: the images have been published once, so `main` has not yet
> moved. It is also not simply a mistake — TASK-177 deployed with nothing published by tagging
> locally built images `:main`, so the base cannot just be pinned without breaking the only
> deployment path this project has verified. The fix is kustomize's `images:` transformer, per
> that task. Recorded here, beside the rule, because a rule stated in one file and broken in
> another is how this went unnoticed for six tasks.

## One Compose file, two modes

`infra/docker-compose.app.yml` writes every image as:

```
image: ${IMAGE_PREFIX:-ministore}/<service>:${IMAGE_TAG:-local}
```

So with no environment set it builds and runs `ministore/<service>:local`, and with

```
IMAGE_PREFIX=ghcr.io/truongkienan/ministore IMAGE_TAG=<short-sha>
```

it runs the published images instead. The defaults are what keep `up --build` working for a
developer with no setup, and **`local` is a tag that is never pushed**, so a local build can
never be mistaken for a published one.

**Two files, not one** — `docker-compose.yml` is the datastores-only development stack
`start-all.sh` has used since Phase 0, with the services on the host. Folding the services into
it would make `docker compose up` start a second copy of every service on the same ports as the
host ones. `docs/architecture.md` records the decision in full.

## Publishing

`.github/workflows/images.yml`, and it is **manual-trigger only**: `workflow_dispatch` with a
`confirm` input that must read `publish`.

That is deliberate rather than cautious. Pushing an image publishes it outside this repository,
which the working agreement reserves for the repository owner — so `on: push` here would mean
the next commit to `main` published thirteen images without anyone deciding to. The workflow
delivers the mechanism; the act is a person pressing "Run workflow".

Reversal trigger: once a deployment pipeline exists (Phase 17/20) and the registry namespace is
established, adding `push: branches: [main]` is a one-line change — at which point every main
build is published under its own immutable short-SHA tag and nothing is overwritten.

**~~Nothing has been published yet~~ — DONE 2026-12-17 (v14.37).** All thirteen images are
pullable from GHCR. Verified the strong way: `docker logout ghcr.io` FIRST, so the pull was
**anonymous**, which proves both that they exist and that the packages are public. Re-checked
anonymously on 2026-12-18 against the registry API — `api-gateway` returns `2d12f5b` and `main`.

## Build cost, and what makes it invisible

| | measured |
|---|---|
| build context before `.dockerignore` | **1.9 GB** |
| build context after | **4.0 MB** |
| of which Java source | 4.3 MB |
| `services/*/target` excluded | 1.1 GB |
| `node_modules` excluded | 589 MB |
| image sizes | 106–167 MB |
| build time per service image | 30–75 s |

Docker sends the entire context to the daemon **before the build starts, once per image** — so
eleven times for the backend. **The build works either way, which is precisely why the cost is
invisible:** nothing fails, it is merely slow every single time.

`sharing=locked` on the Maven cache mount is not optional either. Compose builds in parallel and
BuildKit's default is `sharing=shared`, so eleven Maven processes would write one `~/.m2` at
once — and Maven has **no inter-process locking for its local repository**, so two builds
resolving the same artifact can leave a truncated file that poisons every later build until
somebody clears it.

## Memory limits are load-bearing

Every container carries a `mem_limit` — 512m for a service, 64m for a frontend. This is not
housekeeping.

The Dockerfiles set `-XX:MaxRAMPercentage=75.0`, and `UseContainerSupport` (on by default in 17)
makes the JVM read its **cgroup** limit. **With no limit set, that cgroup is the whole Docker
VM** — so each of eleven JVMs sizes its heap to 75% of *all* available memory and they overcommit
by an order of magnitude. The flag that exists to make a container well-behaved does the opposite
when the container has no limit to be a percentage *of*, and nothing fails loudly: the VM
thrashes.

`-XX:+ExitOnOutOfMemoryError` means a too-small limit shows up as a container that exits and
restarts rather than one silently living in GC. Reversal trigger: a service exiting on OOM under
normal load wants a bigger limit, not a smaller percentage — the percentage already leaves a
quarter for metaspace, thread stacks and the JVM itself.

## Verifying an image is the right one

`docker build` succeeding says nothing about **which service is inside**. Copy-paste between
thirteen near-identical files makes "builds the wrong module" the likeliest error of the lot, and
such an image runs perfectly as the wrong service, on the wrong port, answering the wrong routes.

Read the Spring Boot manifest — `unzip` is present in the alpine JRE:

```
docker run --rm --entrypoint sh ministore/cart-service:local \
  -c 'unzip -p /app/app.jar META-INF/MANIFEST.MF | grep Start-Class'
```

All eleven were verified this way and each holds its own application class.

Note also that **`docker images` and `docker image inspect` disagree**: the former reported
342 MB where the latter said 106 MB for the same image, because `docker images` sums the
multi-platform manifest. Publish the `inspect` figure.

## A verified end-to-end run — TASK-169

Done on 2026-12-13 against the full containerised stack: 19 containers, all healthy, with the
complete purchase flow driven from **inside** the network. The scripts are committed at
`infra/e2e/` so the run is repeatable rather than a claim.

### The procedure

```
cd infra
docker compose -f docker-compose.yml -f docker-compose.app.yml build
docker compose -f docker-compose.yml up -d                       # datastores first
docker compose -f docker-compose.yml -f docker-compose.app.yml up -d

bash infra/e2e/register-service-clients.sh                        # once per fresh database
docker exec -i ministore-postgres psql -U "$POSTGRES_SUPERUSER" -d ministore_address     < infra/postgres/dev-seed/01-address-hierarchy-dev.sql        # once per fresh volume

docker run -d --name e2e-driver --network ministore     --entrypoint sleep curlimages/curl:latest infinity
docker cp infra/e2e/purchase-flow.sh e2e-driver:/purchase-flow.sh
docker exec -e ADMIN_USER -e ADMIN_PASS e2e-driver sh /purchase-flow.sh
docker exec -e ADMIN_USER -e ADMIN_PASS -e ORDER_ID=... e2e-driver sh /purchase-flow-staff.sh
```

**Build first, start second**, and the datastores before the application tier: thirteen image
builds compete with every health check, and each check is a process launch.

**Driven from inside the network, not from the host.** Host port forwarding on this machine
degrades before the engine does (v13.1) — health answered while POSTs on the same port never
reached the service. Inside is also the stronger test: it proves service discovery by container
name, which the host path cannot.

### Two bootstrap steps a fresh database needs, and neither is automatic

Both are deliberate, and both are invisible until something fails oddly.

**Service clients must be registered.** `service_clients` is created with **no seed rows** — that
migration says why in its own words, "a secret committed to a migration is a secret in git
history" — and there is no registration *endpoint*. So a fresh database has an empty registry and
the first service-to-service call fails. `infra/e2e/register-service-clients.sh` does it, reading
secrets from git-ignored `infra/.env`, hashing through htpasswd on **stdin** rather than argv, and
piping straight into psql. The scopes are not decoration: they become the token's authorities, and
they were read off the `@PreAuthorize` annotations rather than guessed —
`product:read` + `inventory:read` for cart and order, `customer:read` for notification.

**The address fixture must be applied.** `infra/postgres/dev-seed/` is mounted nowhere, which that
file states outright: "It runs only when a human runs it." Without it `countries` is empty, so
every address creation fails and the purchase flow stops at the shipping address.

### What a complete run proves

| Step | Observed |
|---|---|
| 19 containers | all healthy, including both nginx frontends |
| Product → publish → stock | created, published, 100 units received |
| Registration → profile | the `customers` row arrives over Kafka in ~1s |
| Shop search and product page | 200, found by `q=`, with a session attached |
| Add to cart | 200 — proves the **three** hops a cart write takes: a service token over REST, catalog *and* inventory over gRPC |
| Order with COD | 201, `MS-20261213-0002` |
| Staff walk | CONFIRMED → PROCESSING → SHIPPED → DELIVERED, following `allowedTransitions` |
| DELIVERED → CANCELLED | refused with **409**, as TASK-207 requires |
| Stock | `on_hand=100 reserved=2` → **`on_hand=98 reserved=0`** — decremented exactly once |
| Notifications | eight documents across both channels, including the despatch notice |

## Troubleshooting

**Both frontends sit `unhealthy` for ever while serving perfectly.** The probe is
`wget http://localhost:8080/` and nginx is configured `listen 8080`, which binds **0.0.0.0 —
IPv4 only**. In these images `localhost` resolves to `::1` first and busybox wget does **not**
fall back, so the probe is refused. Measured inside the container: `127.0.0.1:8080` OK,
`[::1]:8080` refused. The identical probe works for the eleven JVM services because a JVM binds
`:::<port>`, dual-stack, accepting IPv4 through the same socket — so **thirteen identical health
checks, and the two that failed differed in what the SERVER binds, not in what the check says.**
Fixed by adding `listen [::]:8080;`, so all thirteen checks stay one form; pointing the two
checks at `127.0.0.1` instead would leave the next nginx service to inherit the bug by copying a
working one. This was previously blamed on the engine's 500 storm (v13.2) and is not that.

**The shop answers 200 to an anonymous request and 401 to a signed-in one.** `permitAll` governs
**authorization, not authentication**. catalog-service had a single filter chain that listed
`/api/v1/shop/**` as `permitAll` and then attached `oauth2ResourceServer` to the whole thing — so
a bearer token present on a public path was still authenticated first, and this service trusts
only the *internal* issuer, so a perfectly valid **customer** token was a 401 before authorization
was ever consulted. The client's `authInterceptor` attaches the token to every `/api/` request, so
the shop was broken for every signed-in shopper. Fixed with a separate chain for the public paths
carrying **no resource server at all**. Check any service with one chain and a `permitAll` path;
measured, catalog was the only one — cart and address accept a customer token on theirs.

**A purchase runs to DELIVERED and stock never falls.** `on_hand` stays put while `reserved`
climbs. order-service published OrderCreated, OrderConfirmed, three OrderStatusChanged and
OrderDelivered — but **never OrderShipped**, which inventory-service branches on to close the
holds (`case "OrderShipped" -> ship(order)`) and notification-service maps to a despatch notice.
A comment written at TASK-103 said "nothing consumes it yet": true then, false once the consumers
arrived. Nothing failed anywhere — the relay published every row it had and both consumers were
healthy with no lag. Orphaned holds then accumulate against
`ck_inventories_reserved_within_stock` until the variant cannot be ordered at all, so the wrong
number comes a long time before the outage. `ProducedEventCoverageTest` in `common` now asserts
that every consumed type has a producer.

**`POST /api/v1/cart/items` answers 503 UPSTREAM_UNAVAILABLE.** A cart write touches **three**
services and all three failures carry that same status; only cart-service's log names which:
- `internal-identity refused the credentials for client 'cart-service' (401)` — the client is not
  registered. Run `infra/e2e/register-service-clients.sh`.
- `catalog refused cart-service's service token (PERMISSION_DENIED)` — registered, but without
  `product:read` in its scopes.
- a gRPC `Status{code=UNAVAILABLE}` — the host is wrong; `DEADLINE_EXCEEDED` means the channel
  connected and a cold JVM was slow, which is what `TransientRetry` exists for.

**A scope change has no effect.** `ServiceTokenClient` caches the token in a volatile field, so a
caller keeps using the one minted before the change. Restart the caller, or wait for expiry.

**The engine stops answering and `docker version` returns nothing.** Check the **host's** free
memory, not just the engine's `MemTotal`. Measured on 2026-12-13: 15.7 GB total with **1.3 GB
free** — `vmmemWSL` holding 5.2 GB, an IDE 2.4 GB, and the engine carrying a second project's
12-container cluster beside this stack. With Docker stopped and the only distro already stopped,
`wsl --shutdown` returned **7.1 GB**. The per-container memory limits (v13.4) were a real defect
fixed and were never the whole cause.

**`docker exec ... sh /script.sh` says `can't open C:/Program Files/Git/script.sh`.** Git Bash
rewrites a leading `/` in an argument to its install path. Set `MSYS_NO_PATHCONV=1`, or write the
path as `//script.sh`.

**A container is `unhealthy` but the service answers.** Check the port in the healthcheck against
the service's own: a wrong port marks a perfectly well service unhealthy, and every
`depends_on: service_healthy` waiting on it then blocks. Use `wget`, never `curl` — **curl is
absent from `eclipse-temurin:17-jre-alpine`** (the nginx image has both, so this is a uniformity
rule there). A curl-based check fails permanently with "not found", which Docker reports as
simply unhealthy, and the reason is one level down in `docker inspect`.

**catalog-service exits with `AccessDeniedException: /app/media/products`.** A fresh named volume
is created **root-owned** while the container runs as uid 10001. The Dockerfile creates
`/app/media` and chowns it, because Docker initialises an empty named volume *from the image's
contents at that path, ownership included*. An **existing** volume keeps its old ownership, so a
stack that ran before the fix needs `docker volume rm ministore_catalogmedia` once. The failure
is at context initialisation, so the container restart-loops and reports **no health at all**,
which reads exactly like "still starting".

**nginx exits with `host not found in upstream "api-gateway"`.** nginx resolves a literal
`proxy_pass` hostname **at startup** and refuses to start when it does not resolve. The frontend
configs use a *variable* upstream plus a `resolver`, which defers resolution to request time — so
an absent gateway is a 502 on `/api/` only and the static app still serves. If the config instead
dies with `host not found in resolver`, `NGINX_ENTRYPOINT_LOCAL_RESOLVERS` is unset: the base
image's resolver script is **opt-in** and silently exports nothing without it.

**Every product image 404s while the app loads perfectly.** nginx gives a **regex** location
priority over a **prefix** one, so an asset-caching regex matching `.png` swallows `/media/`
paths meant for the gateway. `location ^~ /media/` stops regex matching for that prefix.

**A gRPC call fails with `UPSTREAM_UNAVAILABLE` and the service is up.** Read the gRPC status in
the log before assuming the address is wrong: `UNAVAILABLE` means it could not be reached,
**`DEADLINE_EXCEEDED` means the channel connected and the answer was slow** — a cold JVM against
a 3-second deadline. The second is what `TransientRetry` exists for. And note a cart write
touches **three** services — internal-identity over REST for a service token, plus catalog *and*
inventory over gRPC — so a missing one of the three is indistinguishable from the other two at
the HTTP boundary; only the log names which.

**The engine stops answering mid-start, or `docker logs` returns 500.** Check the memory limits
above first, then compare `docker info --format '{{.MemTotal}}'` against the sum of the limits
plus the datastores: limits only help if the total fits. Build first and start second —
`docker compose build` then `up -d` — because thirteen image builds compete with every
healthcheck, and each check is a process launch.
