#!/usr/bin/env bash
# Register the three service clients internal-identity-service needs -- TASK-169.
#
# WHY THIS SCRIPT EXISTS AT ALL. `service_clients` is created by V3 with NO SEED
# ROWS, and that migration says why in its own words: "A secret committed to a
# migration is a secret in git history." There is also no registration ENDPOINT
# -- internal-identity exposes /service-token for issuing one, and nothing for
# creating a client. So a freshly created database has an empty registry, and
# the first service-to-service call fails.
#
# WHAT THAT LOOKS LIKE IF YOU SKIP IT, because the symptom names nothing:
# `POST /api/v1/cart/items` answers 503 UPSTREAM_UNAVAILABLE, exactly as it does
# when catalog-service or inventory-service is down -- a cart write touches
# three services and all three failures are the same status (v13.1). Only
# cart-service's log distinguishes them:
#
#   internal-identity refused the credentials for client 'cart-service'
#   (401 UNAUTHORIZED). Check that client's secret against service_clients.
#
# SECRETS NEVER APPEAR HERE. They are read from git-ignored infra/.env, hashed
# by htpasswd reading STDIN rather than argv -- a secret on argv is visible in
# `ps` inside that container, the same mistake v14.1 fixed for the Redis
# password -- and piped straight into psql. Nothing is echoed and nothing is
# written to disk. Rule 6.
#
# Idempotent: ON CONFLICT re-hashes, so running it after rotating a secret in
# .env updates the row rather than failing.
#
# Usage:  bash infra/e2e/register-service-clients.sh

set -u
cd "$(dirname "$0")/../.."
set -a; . ./infra/.env; set +a

DOCKER="${DOCKER:-/c/Program Files/Docker/Docker/resources/bin/docker.exe}"
PG="${PG_CONTAINER:-ministore-postgres}"
export MSYS_NO_PATHCONV=1

# BCrypt cost 12, matching internal_users.password_hash. Spring's
# BCryptPasswordEncoder accepts the $2y$ prefix htpasswd emits.
bcrypt() {
    printf '%s' "$1" | "$DOCKER" run --rm -i httpd:alpine \
        htpasswd -niBC 12 x 2>/dev/null | cut -d: -f2
}

register() {
    local client_id="$1" secret="$2" display="$3" scopes="$4"
    if [ -z "$client_id" ] || [ -z "$secret" ]; then
        echo "  SKIPPED $display: client id or secret missing from infra/.env"
        return 1
    fi
    local hash
    hash=$(bcrypt "$secret")
    if [ -z "$hash" ]; then
        echo "  FAILED $display: could not compute a hash (is the httpd image pullable?)"
        return 1
    fi
    PGPASSWORD="$POSTGRES_SUPERUSER_PASSWORD" "$DOCKER" exec -i \
        -e PGPASSWORD="$POSTGRES_SUPERUSER_PASSWORD" "$PG" \
        psql -U "$POSTGRES_SUPERUSER" -d ministore_internal_identity -q -v ON_ERROR_STOP=1 \
        -c "INSERT INTO service_clients (client_id, secret_hash, display_name, scopes, status)
            VALUES ('$client_id', '$hash', '$display', '$scopes', 'ACTIVE')
            ON CONFLICT (client_id) DO UPDATE
               SET secret_hash = EXCLUDED.secret_hash,
                   scopes      = EXCLUDED.scopes,
                   status      = 'ACTIVE',
                   updated_at  = now()" >/dev/null || {
        echo "  FAILED $display: the insert was rejected"
        return 1
    }
    echo "  registered $client_id"
}

echo "Registering service clients against $PG ..."
# THE SCOPES ARE NOT DECORATION - they become the token's authorities.
#
# V3's comment says scopes are "Recorded but NOT enforced yet ... a service token
# authenticates with no authorities at all. That is correct for ProductLookup,
# which requires authentication only." That stopped being true: TASK-197 put
# @PreAuthorize on the rpcs, and each service's decoder maps a service token's
# `scope` claim to authorities (typ=access maps `perms` instead). Registering
# with '{}' therefore produces a token that authenticates and is then refused.
#
# The symptom is again a 503 UPSTREAM_UNAVAILABLE, and again only the caller's
# log names it: "catalog refused cart-service's service token
# (PERMISSION_DENIED). Check that service_clients holds product:read".
#
# Measured from the @PreAuthorize annotations rather than assumed:
#   catalog  ProductLookupGrpcService.getVariants  -> product:read
#   inventory StockCheckGrpcService                -> inventory:read
#   customer InternalCustomerController            -> customer:read
# and cart-service and order-service are the only gRPC callers, both calling
# both rpcs. notification-service calls customer-service over REST for the
# delivery address, which CustomerEmailClient's own comment already named.
register "${CART_SERVICE_CLIENT_ID:-}"         "${CART_SERVICE_CLIENT_SECRET:-}"         "Cart Service"         '{product:read,inventory:read}'
register "${ORDER_SERVICE_CLIENT_ID:-}"        "${ORDER_SERVICE_CLIENT_SECRET:-}"        "Order Service"        '{product:read,inventory:read}'
register "${NOTIFICATION_SERVICE_CLIENT_ID:-}" "${NOTIFICATION_SERVICE_CLIENT_SECRET:-}" "Notification Service" '{customer:read}'

echo
echo "Registry now holds:"
"$DOCKER" exec -e PGPASSWORD="$POSTGRES_SUPERUSER_PASSWORD" "$PG" \
    psql -U "$POSTGRES_SUPERUSER" -d ministore_internal_identity -t \
    -c "select '  ' || rpad(client_id, 22) || status || '  ' || scopes from service_clients order by client_id"
