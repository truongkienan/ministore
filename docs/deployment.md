# MiniStore — Deployment

TASK-193. The release process, rollback, and **what migrations do relative to a service deploy**,
which is the part with a sharp edge in it.

| Field | Value |
|---|---|
| Version | v1.0 |
| Created | 2026-12-13 |
| Covers | TASK-193 — the operational guides |
| Status | Written from the manifests and the Flyway configuration, then checked against the cluster run. **The full stack reaches Ready in-cluster and cannot be sustained on this node** (corrected 2026-12-23) — see "What has not been done" |

This was a 5-line placeholder promising to be "filled in by Phase 17 and Phase 20". Phase 17 is
complete and this is Phase 20.

## What a deploy is, concretely

| # | Step | Where it is defined |
|---|---|---|
| 1 | Build eleven service images and two frontend images | `services/*/Dockerfile`, `frontend/*/Dockerfile` (TASK-164, TASK-165) |
| 2 | Tag each `ghcr.io/truongkienan/ministore/<service>:<short-sha>` | `docs/docker.md` (TASK-168) |
| 3 | Push them | `.github/workflows/images.yml`, **manual trigger only**, with a typed `confirm` gate |
| 4 | Create the two out-of-band Secrets | `deploy/k8s/overlays/local/secrets/README.md` |
| 5 | `kubectl apply -k deploy/k8s/overlays/local` | TASK-170 — the base is never applied directly |

**There is no `:latest`, deliberately, and the second reason is the one that bites** (TASK-168).
Beyond making "which image is running?" unanswerable, **Kubernetes defaults `imagePullPolicy` to
`Always` for `:latest` and `IfNotPresent` for every other tag** — so a moving tag plus a rolling
update lets two nodes run different code under one name, while a pinned tag stays cached and
consistent.

**Two Secrets are created out of band and neither is in this repository.** `ghcr-pull` needs a
PAT only the repository owner can issue; `ministore-tls` is a certificate and key. Without the
first, every pod fails `ImagePullBackOff` with **401 Unauthorized — which reads as a missing
IMAGE rather than a missing credential**. Without the second the Ingress still routes, over HTTP
only, which is a visible degradation rather than a silent one.

## Migrations relative to the deploy — the part worth reading twice

**Flyway runs at pod startup**, inside each service, against that service's own database.
`enabled: true`, `locations: classpath:db/migration`, `baseline-on-migrate: false`, and
`ddl-auto: none` so Hibernate never touches the schema. There is no migration job and no separate
step: **starting the pod is running the migration.**

### No Deployment declares a rollout strategy, so Kubernetes' default applies

That is `RollingUpdate`, and it means a new pod can be migrating **while old pods are still
serving**. The general rule follows: every migration must be backward-compatible with the version
it is replacing — expand, migrate, contract, across two releases.

**THAT MOMENT HAS ARRIVED — TASK-216.** This section used to read "today that rule is not
actually exercised, and it will become load-bearing silently", because only `api-gateway` had
more than one replica and it owns no database. TASK-216 made the outbox claim aggregate-scoped,
which lifted the HPA exclusion, and `deploy/k8s/base/hpa.yaml` now autoscales **catalog-service
and order-service** as well.

**Both own databases.** So for those two the rollout is a genuine overlap: the old pod is still
serving while the new pod has already migrated. The rule below is no longer a precaution for
them, it is a requirement:

- **catalog-service and order-service: expand/contract is mandatory.** A destructive migration
  breaks the old pods that are still taking traffic.
- **The other nine services still run one replica**, so their rollout remains old-pod-out,
  new-pod-migrates. The rule applies to them as discipline rather than necessity — and the day
  one of them gets an HPA, it moves into the paragraph above. `hpa.yaml` says so at the point
  where a fourth would be added.
- **Flyway itself is safe under concurrency** — it takes an advisory lock, so two pods starting
  together serialise rather than both migrating. What is unsafe is the *schema* being ahead of
  the code still serving, which no lock addresses.

The discipline, which was written down before it was needed:

| Change | Safe in one release? | Why |
|---|---|---|
| Add a nullable column | **Yes** | Old code ignores it |
| Add a table | **Yes** | Nothing references it yet |
| Add a NOT NULL column **with a default** | **Yes** | Old inserts omit it and get the default |
| Add a NOT NULL column **without** a default | **No** | Old code's inserts fail immediately |
| Rename a column | **No** | Old code selects a name that has gone |
| Drop a column | **No** | Two releases: stop reading it, then drop it |
| Widen a CHECK constraint | **Yes** | TASK-090 learned the reverse the expensive way — `ck_orders_status` was taken from a list of six when the machine needed eight |
| Narrow a CHECK constraint | **No** | Existing rows may violate it; the migration fails at `apply` |

### Rollback does not roll back the schema

**There are no undo scripts and there will not be** — Flyway Community has no `undo`, and a
hand-written down-migration is a second code path that is never exercised until the worst
possible moment.

So redeploying the previous image tag leaves the **newer schema** in place. That works when the
migration was additive and fails when it was not, which is the practical reason the table above
matters: **an additive migration is also a reversible deploy.**

| To roll back | Do | Not |
|---|---|---|
| A service | `kubectl rollout undo deployment/<name> -n ministore`, or set the image to the previous short SHA | Attempt to reverse the migration |
| A bad migration | Write a **new forward migration** that corrects it | Edit the applied script — Flyway validates checksums and the pod will refuse to start |

**Editing an already-applied migration is the one irreversible mistake here.** `baseline-on-migrate`
is `false` and validation is on, so a changed checksum stops the service at startup with a message
about the script rather than about the deploy.

## Environment promotion

**There is one environment and one overlay, and promotion is not implemented.** `overlays/local`
is the only one, and TASK-170 recorded why it exists at all even as the single case: an overlay
introduced later, to a base that has been applied directly for months, means somebody must work
out which of the base's values were environment-specific all along — a question with no reliable
answer.

Adding a second environment is a new overlay directory, and the things that would differ are
already isolated: the image tag, the Ingress hosts, the replica counts, and the Secret material.
Everything else is in the base on purpose.

## Operational facts that are not obvious from the manifests

- **One node cannot hold the whole system.** 4 CPU and ~5.3 GiB against ~4.2 GiB of requests, so a
  single-node cluster runs a slice (TASK-174, TASK-177). Not a defect — a capacity fact worth
  knowing before `apply`.
- **The datastores are single-replica StatefulSets** (Q-008, TASK-173), so **a node drain is an
  outage** and there are no backups, no point-in-time recovery and no failover. Stated plainly
  because anyone reading this as production-ready should stop there.
- **A missing Secret key is a pod that waits for ever.** With no Secret the events read
  `Error: secret "ministore-credentials" not found` and the pod sits in `ContainerCreating` —
  named, not silent, which is what TASK-171 chose a generator for.
- **`redis-state` runs `noeviction` on purpose.** It must REFUSE a write under memory pressure
  rather than silently discard a cart: a shopper who sees an error is recoverable, one whose cart
  quietly emptied is not.
- **Kafka retention is 7 days, not the documented 30** — no `NewTopic` here calls `.config(...)`,
  so the broker default applies and **a parked `.dlt` record is deleted after a week**. TASK-214
  covers it, and it needs an explicit `--alter` because a `NewTopic` config applies only at
  creation.

## What has not been done

- **~~No image has been published~~ — DONE 2026-12-17 (v14.37).** All thirteen images are at
  `ghcr.io/truongkienan/ministore/<service>:2d12f5b`, published by one "Run workflow" decision
  from the owner, because publishing outside this repository is not something this project does
  on its own. **Re-verified anonymously on 2026-12-18** against GHCR's registry API with a token
  carrying no credentials: `api-gateway` returns tags `2d12f5b` and `main`. Anonymous is the
  strong form of the check — it proves both that the images exist and that the packages are
  public, which is what made TASK-168's own `imagePullSecrets` patch dead weight.
- **The full stack HAS reached Ready in-cluster; what it has not done is STAY there. Corrected
  2026-12-23.** This bullet said "has not been deployed end to end" and that the node "cannot hold
  the whole system" -- both were superseded on 2026-12-14 by Change Log v14.29 and went uncorrected
  for nine days. `kubectl apply -k deploy/k8s/overlays/local` brought **all 19 pods to Running AND
  Ready**, with memory requests of **4994Mi against 5422Mi allocatable**, and **E2E-01 steps 1-12
  pass in-cluster**. The honest claim is therefore neither "fits" nor "does not fit" but **"reaches
  Ready and cannot be sustained"**: left running for roughly forty minutes, services accumulate
  liveness-probe restarts as eleven JVMs contend for 4 CPUs -- inventory-service and
  customer-service reached **10 restarts each**, address-service 7, catalog-service 5, api-gateway
  3 -- and step 13 (add-to-cart) fails with `UPSTREAM_UNAVAILABLE` whenever
  internal-identity-service happens to be mid-restart. **Nothing is misconfigured; the node is too
  small**, so the fix is more CPU or fewer services per node, not a manifest change. The full
  measurements and the two things still unexercised (a sustained stack, and host port publishing,
  which needs a kind cluster created with `extraPortMappings`) are in `kubernetes.md`'s "What has
  NOT been run".
- **A PayPal webhook listener IS registered, and no genuine delivery has been received.**
  Corrected 2026-12-18: this said no listener was registered "because that needs a publicly
  reachable URL". **Registration needs no such thing** -- PayPal does not check reachability,
  measured with a URL on RFC 2606's reserved `example.com`. So `PAYPAL_WEBHOOK_ID` is set and the
  verification call against `/v1/notifications/verify-webhook-signature` now happens instead of
  being short-circuited. **DELIVERY is what needs a reachable URL**, because PayPal signs only
  what it transmits, so no genuine webhook has yet been verified end to end. The endpoint is
  live and refuses everything that is not genuine, which is the correct state for something that
  moves money.
