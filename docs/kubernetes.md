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

## What is not decided here

**Q-008 — whether the stateful datastores run in-cluster** — is still open and gates TASK-173.
Nothing in this layout presumes an answer: a datastore that runs in-cluster gets manifests in
`base/` with `component: datastore`, and one that does not gets a `Service` with no selector
pointing at an external endpoint. Both fit, which is deliberate.

Resource requests and limits, health probes, and the ConfigMap/Secret split are TASK-171 and
TASK-172. The Compose stack's measured figures are the starting point rather than a guess:
`docs/docker.md` records 512m per service, and TASK-167 measured container startup at 13.5s to
43.2s with seven containers running — which is what a `readinessProbe`'s
`initialDelaySeconds` has to accommodate, and why the Compose health checks use a 90s
`start_period`.
