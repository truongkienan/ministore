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

**The images are private**, because a private repository's GHCR packages are. So a pod needs an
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

**Verified in part, and the parts are marked.** Steps 1–4 and 6 have been run against Docker
Desktop's Kubernetes (v14.5); step 5's *full* stack has not, because the node does not fit it —
see "What is settled" below. Nothing here is written from the manifests alone.

### Prerequisites

| # | Needed | Why, and what happens without it |
|---|---|---|
| P1 | A cluster | Docker Desktop's Kubernetes, `kind` or `minikube`. **Verify with `kubectl config get-contexts` before anything else:** with no context `kubectl` falls through to a default address and can answer with whatever else is listening locally — an HTML login page, in one case, which looks nothing like a cluster problem |
| P2 | The images, locally or in a registry | Docker Desktop's Kubernetes **shares the engine's image store**, so tagging local builds as `ghcr.io/<owner>/ministore/<service>:<tag>` and relying on `imagePullPolicy: IfNotPresent` deploys them **without publishing anything** (v14.5) |
| P3 | `infra/.env` and `infra/keys/` | The overlay's `secretGenerator` reads them at apply time. **Absent, the build fails with "cannot find the file specified"**, which is intended: a missing credential should stop a deploy, not produce pods that start and refuse every request |
| P4 | An `imagePullSecret`, if pulling from GHCR | A private repository's packages are private, so without one every pod fails `ImagePullBackOff` with **401 Unauthorized — which reads as a missing image rather than a missing credential** (v14.0) |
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
- **`PGDATA` must point at a subdirectory of the mount**, never the mount: a PersistentVolume often
  arrives carrying a `lost+found`, and postgres refuses a non-empty directory. The commonest reason
  a postgres StatefulSet will not start (v14.1).

### What has NOT been run

**The full stack on one node.** It requests ~4.2 GiB against a 4 CPU / 5.3 GiB node, before
anything else on the engine — so a single-node cluster takes a slice, and the purchase flow against
a full in-cluster deployment is the part of TASK-177 that remains. `client-web` and `dashboard-web`
*have* reached Running **and Ready** there, which proves the local-image path, the nginx `/` probe
and the ConfigMap mount together.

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
