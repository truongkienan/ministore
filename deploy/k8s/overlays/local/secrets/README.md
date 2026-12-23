# Secret material for the local overlay

**Nothing in this directory is committed except this file.** `.gitignore` covers
`deploy/k8s/overlays/*/secrets/*` with an exception for `README.md`, and
`KubernetesSecretTest` asserts that ignore rather than merely asserting that no values are
present today — absence today proves nothing about tomorrow, and a `secrets.env` that is *not*
ignored is committed by the next `git add -A`.

This mirrors the role `infra/.env` and `infra/keys/` already play for Compose. It is deliberately
the same shape, so there is one habit to learn rather than two.

## What to create here

### `secrets.env`

The genuine credentials. Copy the keys from `infra/.env.example` and use the values from
your own `infra/.env`:

```
POSTGRES_SUPERUSER_PASSWORD=
CUSTOMER_AUTH_DB_PASSWORD=
INTERNAL_IDENTITY_DB_PASSWORD=
CUSTOMER_DB_PASSWORD=
ADDRESS_DB_PASSWORD=
CATALOG_DB_PASSWORD=
INVENTORY_DB_PASSWORD=
CART_DB_PASSWORD=
ORDER_DB_PASSWORD=
PAYMENT_DB_PASSWORD=
MONGO_ROOT_PASSWORD=
MONGO_APP_PASSWORD=
REDIS_CACHE_PASSWORD=
REDIS_STATE_PASSWORD=
CART_SERVICE_CLIENT_SECRET=
ORDER_SERVICE_CLIENT_SECRET=
NOTIFICATION_SERVICE_CLIENT_SECRET=
PAYPAL_CLIENT_SECRET=
PAYPAL_CLIENT_ID=
PAYPAL_WEBHOOK_ID=

# notification-service's Mongo connection string, which EMBEDS the password and
# so cannot live in the ConfigMap. The host is `mongo`, the Service name:
# mongodb://notification_user:<MONGO_APP_PASSWORD>@mongo:27017/ministore_notification?authSource=ministore_notification
NOTIFICATION_MONGO_URI=

# THE BOOTSTRAP ADMINISTRATOR - without these a cluster has NOBODY who can sign
# in. internal-identity-service creates this account at startup and there is no
# registration endpoint for internal users by design, so an empty
# `internal_users` table is a dead end rather than an inconvenience. Found on a
# real cluster (TASK-177): every pod healthy, dashboard unusable.
#
# All four are here rather than in the ConfigMap because the ConfigMap is
# COMMITTED and a username and an email address identify the owner's own
# account - v13.9's test, not "is it a credential?".
BOOTSTRAP_ADMIN_USERNAME=
BOOTSTRAP_ADMIN_EMAIL=
BOOTSTRAP_ADMIN_FULL_NAME=
BOOTSTRAP_ADMIN_PASSWORD=
```

**`BOOTSTRAP_ADMIN_PASSWORD` must be at least 12 characters, and your `infra/.env` password
probably is not.** That file sets `INTERNAL_PASSWORD_MIN_LENGTH=3` for development; the cluster
carries no such override, so the minimum there is the real one. Copying the development value
across does not produce a rejected login - it kills internal-identity-service at startup with
`IllegalStateException: BOOTSTRAP_ADMIN_PASSWORD must be at least 12 characters`, exit 1, and the
pod sits in CrashLoopBackOff looking like a broken image until somebody reads the log. Generate a
fresh one for the cluster instead of copying; the two environments have no reason to share it.

**`PAYPAL_CLIENT_ID` and `PAYPAL_WEBHOOK_ID` are here, and an earlier draft of this file said
they were not.** Neither is a credential — an identifier is not a secret — but **this overlay's
ConfigMap is committed**, where `infra/.env` never was. So the question is not "is it a
credential?" but **"does committing this value disclose anything about the owner's accounts?"**,
and a PayPal client id names a specific PayPal account.

The three `*_SERVICE_CLIENT_ID` values stay in the ConfigMap, because they are literally the
service names: `cart-service` discloses nothing.

`PAYPAL_WEBHOOK_ID` may be blank, and an empty value is correct rather than a placeholder -- an
empty id makes `PayPalWebhookVerifier` refuse every webhook, which is the right state for an
endpoint that moves money and cannot prove who is calling it.

**CORRECTED 2026-12-18:** this said the value was "blank until TASK-178 gives the webhook a
publicly reachable URL to register against". **PayPal does not check that a webhook URL is
reachable when a listener is registered** -- measured, with a URL on RFC 2606's reserved
`example.com`, accepted outright -- so an id is obtainable with no deployment at all, and one is
registered now. What needs a reachable URL is **delivery**, because PayPal signs only what it
transmits. See `docs/testing.md`.

### `keys/`

The two JWT key pairs, by the names the ConfigMap's `*_KEY_PATH` entries mount:

```
keys/customer-auth-private.pem
keys/customer-auth-public.pem
keys/internal-identity-private.pem
keys/internal-identity-public.pem
```

Copy them from `infra/keys/`. The **path** is configuration and lives in the ConfigMap; the
**file** is the secret and lives here.

## The registry pull secret, which is NOT generated here

TASK-168's images live in GHCR. A private repository's packages are private — so without a
pull secret every pod fails with `ImagePullBackOff` and `401 Unauthorized`, **which reads as a
missing image rather than a missing credential.**

It is created out-of-band rather than from a file in this directory, because it needs a GitHub
personal access token with `read:packages` — a credential only the repository owner can issue, and
one that should never pass through this repository at all:

```
kubectl create secret docker-registry ghcr-pull   --namespace ministore   --docker-server=ghcr.io   --docker-username=<github-username>   --docker-password=<a PAT with read:packages>
```

**THE OVERLAY NO LONGER PATCHES THIS IN, AND THE SECRET IS NOT NEEDED — corrected 2026-12-23.**
This said "the overlay patches `imagePullSecrets: [{name: ghcr-pull}]` onto every Deployment, so a
fourteenth service inherits it". That was true of TASK-168 and false from 2026-12-17, when the
repository became public and the images were published: they pull **anonymously** (`docker logout
ghcr.io` first, then `docker pull ...:2d12f5b` succeeded), so the patch named a secret nobody
creates and was removed. `kubectl kustomize overlays/local` now contains **zero**
`imagePullSecrets`, and the reasoning sits beside the removal in `kustomization.yaml`.

**So do not issue the token above.** The `kubectl create secret docker-registry` command is kept
only for the case where the packages are made private again; running it today creates an unused
secret and puts a personal access token on the machine for no reason.

## Why a generator rather than a committed Secret manifest

A `Secret` manifest holds base64, and base64 is not encryption — committing one publishes the
credential to everyone with repository access and to every clone and fork for ever. kustomize's
`secretGenerator` reads these files at `apply` time instead, so the repository holds the *shape*
of the secret and never its contents.

The accepted cost is that `kubectl apply -k` fails with a clear "no such file" until somebody
populates this directory, rather than deploying something half-configured. That is the right way
round: a missing credential should stop a deploy, not produce a pod that starts and then refuses
every request.

Reversal trigger: a real cluster with a secrets manager — External Secrets, Sealed Secrets or a
cloud KMS — replaces the generator with a reference, and then nothing needs to be copied by hand
at all. That is the proper answer for anything beyond a local cluster, and this is explicitly the
local overlay.
