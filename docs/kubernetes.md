# MiniStore — Kubernetes

Manifest layout, naming and labelling conventions, and the namespace. Written by TASK-170;
TASK-171 onwards fill in ConfigMaps, Secrets, deployments, probes and limits.

## Layout

```
deploy/k8s/
  base/                     every manifest, environment-independent
    kustomization.yaml
    namespace.yaml
  overlays/
    local/                  what differs for a local cluster
      kustomization.yaml
```

Apply an **overlay**, never the base:

```
kubectl apply -k deploy/k8s/overlays/local
```

**Kustomize rather than Helm or raw manifests**, for one reason that outweighs the others:
`kustomize` ships *inside* kubectl, so `apply -k` needs no tool nobody has installed. Helm would
add a release lifecycle and a template language for a system with one environment today; raw
manifests would mean duplicating thirteen deployments per environment, which is exactly how two
environments drift apart.

**The `local` overlay is empty of patches on purpose.** It exists so the base is never applied
directly. An overlay introduced later, to a base that has been applied directly for months, means
somebody has to work out which of the base's values were environment-specific all along — and
that is a question with no reliable answer.

Accepted cost: one extra directory level for a single environment. Reversal trigger: if a second
environment never arrives *and* TASK-177 closes Phase 17 with one overlay, collapsing it is a
two-file change.

## The namespace

One namespace, `ministore`, for the whole system.

**Not one per service.** This is a single application whose thirteen containers are deployed and
versioned together, so per-service namespaces would buy isolation nobody needs here while making
every NetworkPolicy and every service DNS name longer — `catalog-service` becomes
`catalog-service.catalog.svc.cluster.local`, and TASK-173's NetworkPolicy would need a rule per
pair rather than one per role.

Reversal trigger: a second environment sharing one cluster. The name then carries the environment
(`ministore-staging`), which is why the namespace lives in `base/` and the overlay is free to
patch it — `namespace:` in a kustomization is one line.

## Labels

The standard `app.kubernetes.io/*` set, on everything:

| label | value |
|---|---|
| `app.kubernetes.io/name` | the service's own name, e.g. `catalog-service` |
| `app.kubernetes.io/part-of` | `ministore`, always |
| `app.kubernetes.io/component` | `service`, `frontend`, `datastore`, `gateway` or `namespace` |
| `app.kubernetes.io/managed-by` | `kustomize` |

**The standard keys, not invented ones.** kubectl, dashboards and service meshes all read
`app.kubernetes.io/*`; a bespoke `ministore/role` label is invisible to every one of them. The
payoff is concrete: `kubectl get all -l app.kubernetes.io/part-of=ministore` is the whole reason
to be consistent, and `-l app.kubernetes.io/component=datastore` is how Q-008's answer gets
inspected whichever way it goes.

`part-of` and `managed-by` are applied **by the base kustomization** rather than repeated in
every file, with `includeSelectors: false` so they decorate metadata without being added to pod
selectors — a label added to a selector cannot be changed on a running Deployment, because
`spec.selector` is immutable.

Each manifest still declares its own `name` and `component`, because those differ per resource
and a kustomization-wide value would be wrong for twelve of thirteen.

## Naming

A resource is named after its service, with no prefix: `catalog-service`, not
`ministore-catalog-service`. The namespace already carries that, and
`ministore/ministore-catalog-service` reads badly in every `kubectl` output. The two frontends keep
their image names — `client-web` and `dashboard-web` — so a manifest, an image and a Compose
service all say the same word.

File names match: `deploy/k8s/base/<resource>.yaml`, one resource kind per file where it is
distinct enough to name, and `<service>.yaml` once a service has a Deployment plus a Service that
are only ever changed together.

## Images

From TASK-168's scheme: `ghcr.io/truongkienan/ministore/<service>:<short-sha>`.

**Never `:latest` in a manifest.** Kubernetes defaults `imagePullPolicy` to `Always` for
`:latest` and `IfNotPresent` for every other tag, so a moving tag plus a rolling update lets two
nodes run different code under one name. `docs/docker.md` has the full reasoning.

**The images were private**, because a private repository's GHCR packages are. So a pod needs an
`imagePullSecret`, and its absence looks like `ImagePullBackOff` with `401 Unauthorized` — which
reads as a missing image rather than a missing credential. TASK-171 creates it, and the overlay
is where it belongs.

## Probes

Three kinds, and they answer different questions — TASK-174.

| probe | question | the eleven services | the six datastores |
|---|---|---|---|
| `startupProbe` | has it finished booting? | `/actuator/health/liveness`, 5s × 36 | none |
| `readinessProbe` | can it serve? | `/actuator/health/readiness` | the real command (`pg_isready`, `mongosh`, `redis-cli`) |
| `livenessProbe` | is it still there? | `/actuator/health/liveness` | **`tcpSocket`** |

**The `startupProbe` is the one a JVM needs.** TASK-167 measured container startup at 13.5s–43.2s
with seven containers running, and **74 seconds for the gateway's web context alone with thirteen
booting together.** A liveness probe sized for that is useless afterwards; one sized for steady
state kills a pod that is merely booting. The startup probe holds liveness off until the pod
answers once, and its failures don't count against liveness.

The frontends have no startup probe: nginx is ready in about a second, so three minutes would only
delay a failure being noticed.

**The datastores' liveness is a socket check, not their readiness command**, and the distinction
matters twice over:

- Their readiness commands are expensive. `mongosh` is a node process, and kafka's is a JVM launch
  TASK-167 measured at *exactly* ten seconds. Running either every twenty seconds as liveness
  would cost more than it detects.
- **A liveness probe that fails under load restarts a datastore that is merely busy**, which makes
  an outage worse. A socket check cannot do that — it fails when the process has stopped
  listening, which is exactly what liveness is for.

**The probe paths exist because the ConfigMap says so.** Spring Boot creates
`/actuator/health/{liveness,readiness}` *only when it detects a Kubernetes platform*, from the
`KUBERNETES_SERVICE_HOST` variable the kubelet injects — and no service sets
`management.endpoint.health.probes.enabled` in its own yaml. One ConfigMap entry makes it
explicit, because resting thirteen pods' probes on an implicit platform detection is the class of
thing v11.45 and v11.98 were both caught by. Without it a readiness probe 404s, **and a pod that
never becomes ready takes its Service's endpoints with it.**

## Resources — requests everywhere, memory limits everywhere, no CPU limits

| | requests | limits |
|---|---|---|
| CPU | **yes, all 19 workloads** | **no, deliberately** |
| memory | yes, all 19 | yes, all 19 |

**A memory limit is essential and a CPU limit is usually harmful**, and the asymmetry is the whole
point:

- A **memory** limit stops one pod taking down a node, and it is what makes
  `-XX:MaxRAMPercentage=75.0` mean anything at all: `UseContainerSupport` reads the **cgroup**
  limit, so with none set each JVM sizes its heap to 75% of the whole node. v13.4 measured exactly
  that in the Compose file, where eleven unlimited JVMs took the Docker engine down four times.
- A **CPU** limit causes CFS **throttling**, not termination. A throttled JVM suffers latency
  spikes considerably worse than the overcommit the limit prevents, and the pod gives no signal
  beyond being slow. Requests already give the scheduler what it needs to pack honestly.

Reversal trigger: a noisy-neighbour problem traced to one workload's CPU use. The fix is then a
limit on **that** workload, not a blanket policy.

Memory figures come from measurement rather than taste: 512Mi per service is the Compose value
TASK-167 arrived at, 64Mi for an nginx serving static files, and redis-cache's limit sits
**above** its own `--maxmemory 256mb` so Redis evicts by its `allkeys-lru` policy before the kernel
OOM-kills it — a limit *at* maxmemory means the process dies instead of evicting, which is the
opposite of what the policy is for.

## Autoscaling — three HPAs, and what the third one cost to earn

`base/hpa.yaml` holds HorizontalPodAutoscalers for **api-gateway, catalog-service and
order-service**. TASK-176 could only create the first; TASK-216 earned the other two.

**It needs `metrics-server`, which is NOT part of Kubernetes** and is not installed by Docker
Desktop either. Without it the HPA reports `<unknown>` for the metric and **never scales — it
does not error**, which is the failure mode worth knowing before concluding the targets are
wrong. Check with `kubectl get hpa -n ministore`: an `<unknown>/70%` in the TARGETS column means
the metric source is missing, not that the workload is idle.

**Why only these three.** Everything else is excluded for a reason, and the reasons differ — the
manifest records each one at length. In summary: the stateful workloads do not scale by replicas
at all (a second postgres is a *replica* needing a primary election; a second redis-cache
*divides* the hit rate); the frontends could scale safely but have nothing to gain, since the
Ingress controller saturates first and is not in this namespace; and inventory, payment and
customer-auth are simply undemanded — no load has been measured against them. That last one is a
scope decision, not a constraint, and `hpa.yaml` says what to do when it changes.

**What the relay exclusion was, and what replaced it.** Five services run an outbox relay, and
until TASK-216 its claim took no lock: two replicas read the same unpublished rows and published
them concurrently. Duplicates would have been survivable — every consumer is idempotent — but
**reordering is not**, because an out-of-order older event is a *different* event. TASK-216 made
the claim aggregate-scoped, so one aggregate has one publisher at a time. The blanket exclusion
is therefore gone, and in its place `KubernetesManifestTest` asserts a **pairing**: if any
relay-running service is autoscaled, the claim must still be aggregate-scoped. Reverting the
claim turns the manifest guard red even though no manifest changed.

**Scaling these two brought one obligation with it:** catalog-service and order-service own
databases, so their rolling updates are now a genuine overlap — old pod serving while the new pod
has already migrated. Migrations for those two must be expand/contract. See `deployment.md`.

## The deployment procedure — TASK-177

**Verified against a real cluster on 2026-12-14 (v14.29), and what is still unverified is marked.**
Every step below has been run on Docker Desktop's kind-based Kubernetes v1.36.1, single node,
4 CPU / 5.3 GiB. **All 19 pods reached Running and Ready, and E2E-01 steps 1–12 passed from inside
the cluster.** Nothing here is written from the manifests alone, and three defects in this document's
own procedure were found by running it — they are in "What each failure looks like" below.

**The one thing this cluster could not do is SUSTAIN the stack.** It reaches all-Ready and then
services accumulate liveness-probe restarts under CPU contention; see "What has NOT been run".

### Prerequisites

| # | Needed | Why, and what happens without it |
|---|---|---|
| P1 | A cluster | Docker Desktop's Kubernetes, `kind` or `minikube`. **Verify with `kubectl config get-contexts` before anything else:** with no context `kubectl` falls through to a default address and can answer with whatever else is listening locally — an HTML login page, in one case, which looks nothing like a cluster problem |
| P2 | The images, locally or in a registry | Docker Desktop's Kubernetes **shares the engine's image store**, so tagging local builds as `ghcr.io/<owner>/ministore/<service>:<tag>` and relying on `imagePullPolicy: IfNotPresent` deploys them **without publishing anything**. **Re-confirmed on the kind-based provisioning (v14.29)**, which was not obvious — a kind node normally has its own containerd store and needs `kind load docker-image` — but Docker Desktop backs both with the same containerd, so 13 retagged local images were found with no registry and no load step |
| P2b | Two bootstrap steps a fresh database needs, **neither of which is automatic** | `service_clients` has **no seed rows and no registration endpoint** (a secret in a migration is a secret in git history), and the address hierarchy fixture is mounted nowhere on purpose. Without the first, the first service-to-service call is a 503 whose three possible causes **only the caller's log separates**; without the second, checkout has no address to use. Run `infra/e2e/register-service-clients.sh` and apply `infra/postgres/dev-seed/01-address-hierarchy-dev.sql`, against the **cluster's** postgres — it is a different database from Compose's |
| P3 | `infra/.env` and `infra/keys/` | The overlay's `secretGenerator` reads them at apply time. **Absent, the build fails with "cannot find the file specified"**, which is intended: a missing credential should stop a deploy, not produce pods that start and refuse every request |
| P4 | An `imagePullSecret` — **not needed, and no longer patched in** | A PRIVATE repository’s packages are private, so without one every pod fails `ImagePullBackOff` with **401 Unauthorized — which reads as a missing IMAGE rather than a missing credential** (v14.0). **Corrected 2026-12-23:** this row said "nothing has ever been published, so verify rather than assume" and that "the overlay still patches the secret in". Both were false from 2026-12-17 — the images were published that day and pull **anonymously** (`docker logout` first), so the patch named a secret nobody creates and was **removed**. Verified by the built output: `kubectl kustomize overlays/local` contains **zero** `imagePullSecrets`. Needed again only if the packages are ever made private |
| P5 | `metrics-server`, for the HPAs only | Not part of Kubernetes. Without it an HPA reports `<unknown>` and **never scales, without erroring** |

### The steps

```
# 1. Confirm which cluster you are pointed at. Do not skip this.
kubectl config current-context

# 2. Build the overlay WITHOUT applying it, and read what comes out.
kubectl kustomize deploy/k8s/overlays/local | head -40

# 3. Apply.
kubectl apply -k deploy/k8s/overlays/local

# 4. Watch the datastores become ready before expecting anything of the services.
kubectl get pods -n ministore -w

# 5. Then the services. Expect a slow first start: TASK-167 measured 13.5s-43.2s
#    per container, and 74s for the gateway's web context alone with thirteen
#    booting together - which is why every service has a startupProbe.
kubectl get deploy -n ministore

# 6. Reach it.
kubectl get ingress -n ministore
```

### What to check, and what each failure looks like

- **A pod stuck in `ContainerCreating` for ever** — the Secrets landed in the wrong namespace. A
  kustomization's namespace transformer applies only to resources *that* kustomization builds, and
  the overlay generates its Secrets itself, so the overlay must set `namespace:` too. `kubectl
  apply` prints `secret/ministore-credentials configured` either way, **and that is true** (v14.15).
- **postgres or mongo refusing to initialise while naming the variable it wants** — `envFrom`
  cannot rename a key, so the superuser password has to be mapped explicitly (v14.15).
- **A Service with no endpoints** — its selector does not match its pods. The DNS name resolves and
  `kubectl get svc` looks healthy; callers get a connection refused that looks like the *other*
  service being down (v14.0).
- **A readiness probe answering 404** — Spring Boot creates
  `/actuator/health/{liveness,readiness}` only when it detects Kubernetes, and no service sets
  `probes.enabled`, so the ConfigMap sets `MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED`. A pod that
  never becomes ready takes its Service's endpoints with it (v14.0).
- **Kafka restarting for ever with `UnknownHostException: kafka-0.kafka-headless`** — and its
  headless Service exists, with a **correct selector**, which is what makes this one hard. A
  headless Service publishes an endpoint, and therefore a DNS record, only for a pod that is
  **Ready**; Kafka's KRaft controller must reach itself as a quorum voter at
  `kafka-0.kafka-headless:9093` *before* it can be ready. Not ready → no DNS → cannot reach itself
  → never ready, restarting on its liveness probe (exit 143) for ever. Diagnose it by comparing
  endpoints: `kafka-headless` had **none** while `postgres-headless` and `mongo-headless` each had
  one, because those two do not need to find themselves. Fixed by `publishNotReadyAddresses: true`
  **on kafka's headless Service only** — publishing a not-ready *database* address would hand
  clients a server that is still starting. **Compose cannot reproduce this at all**: Docker's
  embedded DNS resolves a container name as soon as the container exists (v14.29).
- **Every pod healthy and nobody can sign in** — `internal_users` is empty. `application.yml`
  reads `${BOOTSTRAP_ADMIN_ENABLED:false}`, so a cluster that says nothing about it gets **no
  administrator**, and because internal users are created only *by* an administrator there is no
  way to make one afterwards. There is no error anywhere: 19 pods Ready, every probe green, every
  dashboard login a plain 401. The ConfigMap sets the flag; the username, email, full name and
  password live in the **Secret**, because the ConfigMap is committed and those four identify the
  owner's own account (v14.29).
- **internal-identity-service in CrashLoopBackOff that looks like a broken image** — read the log:
  `IllegalStateException: BOOTSTRAP_ADMIN_PASSWORD must be at least 12 characters`, exit 1.
  `infra/.env` sets `INTERNAL_PASSWORD_MIN_LENGTH=3` for development and **the cluster carries no
  such override**, so a development password copied across kills the service at context start.
  Generate a separate one for the cluster (v14.29).
- **A `rollout restart` that never finishes, on a small node** — Kubernetes defaults a Deployment
  to `maxSurge: 25%`, so a restart **adds** JVMs before removing any. Measured here: pods went
  19 → 22, the new containers could not boot inside the 180s startup budget, the kubelet killed
  them, and because the new pod never became Ready **the old one was never removed** — so the node
  stayed oversubscribed and the rollout deadlocked on itself. The local overlay sets
  `maxSurge: 0`; the base keeps the default, because a multi-node cluster *should* surge (v14.29).
- **`PGDATA` must point at a subdirectory of the mount**, never the mount: a PersistentVolume often
  arrives carrying a `lost+found`, and postgres refuses a non-empty directory. The commonest reason
  a postgres StatefulSet will not start (v14.1).

### What has NOT been run

**A SUSTAINED full stack on one node, and this corrects v14.5 in both directions.** That entry said
the stack "does not fit a single-node cluster". It **fits at rest** — all 19 pods Ready, memory
requests 4994Mi against 5422Mi allocatable — and it **cannot be sustained**: left running, services
accumulate liveness-probe restarts as the JVMs contend for 4 CPUs. Measured over roughly forty
minutes: inventory-service and customer-service reached **10 restarts each**, address-service 7,
catalog-service 5, api-gateway 3. Nothing is misconfigured; the node is simply too small to keep
eleven JVMs responsive.

So the honest claim is neither "fits" nor "does not fit" but **"reaches Ready and cannot stay
there"**, which has a different fix: more CPU, or fewer services per node.

**What that cost concretely:** E2E-01 steps 1–12 pass in-cluster — internal login, the forced
password change, product creation and publication, the Kafka-created inventory row, stock receipt,
customer registration, the Kafka-delivered profile row, search, and the product page. **Step 13,
add-to-cart, fails** with `UPSTREAM_UNAVAILABLE` whenever internal-identity-service happens to be
mid-restart — cart needs a service token from it. That is the contention above and not a defect in
the manifests; the same step passes against Compose.

**The Kafka fix is confirmed on a FRESH POD, and a full cold start is not claimed.** Scaling the
StatefulSet from zero after the fix produced **zero `UnknownHostException`** in its log - so
`publishNotReadyAddresses` works on a pod that has never been Ready, not merely as a rescue for
one already deadlocked, which is the weaker thing the original run proved. What could not be
completed is the pod reaching Ready: with the 20-container Compose stack also running, `kubectl`
calls themselves began timing out, which is the same contention "What has NOT been run" describes
above and not a new fault. **Run the two one at a time.**

**THE INGRESS IS NOW VERIFIED, AND GETTING TO IT FOUND A PROVISIONING GAP (2026-12-17).** The
owner installed ingress-nginx, and the five behaviours that have a Compose counterpart match it
exactly: `/` answers **200**, the deep link `/shop/anything` answers **200** so the SPA fallback
works, `index.html` carries all three security headers **alongside its own
`Cache-Control: no-store`** - v14.9's finding confirmed on the cluster, since nginx inherits
`add_header` only where the current level sets none - a hashed asset carries
**`max-age=31536000`** and **`public, immutable`**, and `/api/v1/shop/products` answers **503**
rather than 404, which is the evidence that matters: the Ingress ROUTED it to api-gateway, which
was scaled to zero, instead of serving it from the static tier.

**WHAT THE ROUTE TO THAT RESULT COST, AND IT IS A REAL DEFECT OF THIS CLUSTER RATHER THAN OF THE
MANIFESTS.** `http://localhost/` answered **404 with `Server: Microsoft-HTTPAPI/2.0`** - Windows'
own HTTP.sys, not nginx at all. ingress-nginx's kind provider binds the controller with
**`hostPort: 80` and `hostPort: 443`**, which publishes those ports on the *kind node container*,
and a kind cluster is normally created with `extraPortMappings` to forward them to the host.
**Docker Desktop's managed cluster has none** - `docker ps` shows the node publishing nothing -
so nothing from the cluster ever reaches the host's port 80. Everything above was therefore
measured through `kubectl port-forward` to the controller Service, which exercises the Ingress
RULES and deliberately does not claim anything about host port publishing.

**THE RATE LIMIT MATCHES TOO -- CORRECTED 2026-12-18 (v14.41). IT WAS NEVER BROKEN; THE
MEASUREMENT WAS.** This section previously read "the one behaviour that does not match is the
rate limit" and recorded the cause as unknown, with a leading candidate that ingress-nginx
might DELAY where Compose REJECTS. **That candidate was wrong, and so was the claim that an
absent backend had been ruled out -- an absent backend is the entire explanation.**

Measured, against a LIVE api-gateway, 300 requests at 40 in parallel:

| Status | Count |
|---|---|
| `429` from the limiter | **249** |
| `404` from api-gateway | 43 |

and nginx's own error log carries **249 `limiting requests` entries**, one per rejection. The
limiter works.

**THREE INDEPENDENT REASONS THE ORIGINAL RUN COULD NOT SEE IT, AND ANY ONE WOULD HAVE SUFFICED.**

**1. A backend with no endpoints short-circuits BEFORE the limiter, in a different nginx phase.**
The generated location runs `balancer.rewrite()` inside a `rewrite_by_lua_block`, and nginx's
**rewrite** phase runs before the **preaccess** phase where `limit_req` lives. With the
Deployment scaled to zero that Lua exits 503 immediately, so `limit_req` is never evaluated --
confirmed by the access log, which shows upstream `[ministore-api-gateway-8090]`, an empty
endpoint field and `0.000` upstream time, and by nginx logging **zero** `limiting requests`
entries across 300 requests. Scaling api-gateway to 1 changed nothing but this, and the 429s
appeared at once. **The earlier run's "20 requests against a live api-gateway" is the part that
does not survive scrutiny**: 20 is below the burst, so it could not have rejected anything even
with a live backend.

**2. ingress-nginx rejects with 503, not 429.** `limit_req_status` defaults to **503** in the
generated config, where Compose's `limit_req ... nodelay` answers 429. So a run counting 429s
finds none **even when the limiter is firing**, and the 503 it does return is indistinguishable
from the 503 of an absent backend -- the two confounders compound rather than cancel. The
measurement above set `limit-req-status-code: "429"` on the controller ConfigMap so that a 429
could come from nothing else.

**3. The burst is 50, so 60 requests is barely over it.** `limit-rpm: 10` with
`limit-burst-multiplier: 5` gives `burst=50`, and 60 or 70 requests issued as separate `curl`
processes through a `kubectl port-forward` take long enough for the 10/minute budget to
replenish most of the excess. Firing 300 in one `curl --parallel` process took **1 second** and
left no doubt.

**THE DIRECTIVES, READ BACK FROM THE CONTROLLER, SO NONE OF THIS RESTS ON INFERENCE:**

```
limit_req_status                503;                          # line 147, the default
limit_req_zone $limit_<hash> zone=<name>_rpm:5m rate=10r/m;    # line 271
limit_req zone=<name>_rpm burst=50 nodelay;                    # 4 locations
```

**`nodelay` is present**, which is what retires the recorded candidate outright: it rejects, it
does not queue. The four locations are `/api/v1/auth/` and `= /api/v1/auth` on each of the two
hosts, and the allowlist `geo` block is `default 0` with no entries, so every client IP is
limited rather than exempted.

**READING `/etc/nginx/nginx.conf` FROM GIT BASH NEEDS A DOUBLED SLASH, AND THE FIRST ATTEMPT
SILENTLY READ NOTHING.** `kubectl exec ... -- cat /etc/nginx/nginx.conf` had the path rewritten
by MSYS into `C:/Program Files/Git/etc/nginx/nginx.conf`, which does not exist -- and the
resulting empty output read exactly like "the limiter is absent from the config", which is the
opposite of the truth. Use `//etc/nginx/nginx.conf`. **A grep that finds nothing because the
file was never read looks identical to a grep that finds nothing because the directive is
missing**, and only checking that the instrument works tells them apart.

**THE ONE REAL DIFFERENCE LEFT IS THE STATUS CODE, AND IT IS WORTH CLOSING.** A rate-limited
client should get **429 Too Many Requests**, which is what Compose returns and what a client can
act on; **503 is indistinguishable from an outage**, which is precisely the confusion that cost
this investigation two wrong conclusions. The code is a controller-wide ConfigMap key and has no
per-Ingress annotation, so it cannot live in `deploy/k8s/`:

```bash
kubectl patch configmap ingress-nginx-controller -n ingress-nginx --type merge \
  -p '{"data":{"limit-req-status-code":"429"}}'
```

**This is a required step when installing the controller**, not an optional tuning, and it is the
reason `ministore-auth` carries a comment pointing here. Reversal trigger: ingress-nginx changing
its own default to 429, at which point the patch becomes a no-op rather than wrong.

**And the first attempt over HTTP answered 308, which is not a fault:** ingress-nginx redirects
to HTTPS by default, so the tests run against the TLS port with `--resolve` and `-k`. **That
redirect also pre-empts the limiter** -- it is a `return 308` in the rewrite phase, so plain-HTTP
requests never reach `limit_req` either. 70 HTTP requests gave **70 x 308 and zero rejections**,
a fourth way to measure nothing.

## What is settled, and what a reader should not re-litigate

**Q-008 — whether the stateful datastores run in-cluster — is RESOLVED (v14.1): they do.**
PostgreSQL, MongoDB, Kafka and both Redis instances are StatefulSets in `base/`, except
`redis-cache`, which is a Deployment with no claim because it runs `--save ""`, `--appendonly no`
and `allkeys-lru` — a cache expected to lose everything, so a volume would imply a durability it
has never had.

The cost is stated rather than discovered later: **no backups, no point-in-time recovery, no
failover, and one replica each, so a node drain is an outage.** The reversal trigger is that each
datastore becomes managed and the only change is the host in the ConfigMap — which is why every
application reads its datastore host from there and never from a literal.

Resource requests and limits, health probes and the ConfigMap/Secret split are **done** -
TASK-171, TASK-172 and TASK-174 - and have their own sections above. The Compose figures they
start from are measured rather than guessed: `docs/docker.md` records 512m per service, and
TASK-167 measured container startup at 13.5s to 43.2s with seven containers running, which is
what a `startupProbe` has to accommodate and why the Compose health checks use a 90s
`start_period`.
