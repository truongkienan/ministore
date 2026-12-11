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

**The consequence of that default, which is easy to miss:** these images are **private**, so a
Kubernetes cluster needs an `imagePullSecret` to pull them. Phase 17 owns creating it, and
`ImagePullBackOff` with `401 Unauthorized` is what its absence looks like — not a missing image.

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

**Nothing has been published yet**, so no image is pullable from GHCR at the time of writing.
TASK-168's "tagged images exist in the registry and are pullable" needs that first manual run.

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

## Troubleshooting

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
