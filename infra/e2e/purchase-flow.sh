#!/bin/sh
# E2E-01, Cash on Delivery, against the containerised stack -- TASK-169/TASK-183.
# See docs/e2e-scenarios.md for the scenario this implements, step for step.
#
# POSIX sh, not bash: it runs INSIDE a container on the `ministore` network,
# because host port forwarding on this machine degrades before the engine does
# (v13.1) -- health answered while POSTs on the same port never reached the
# service. Driving it from inside is also the stronger test: it proves service
# discovery by container name, which the host path cannot.
#
#   docker run -d --name e2e-driver --network ministore \
#       --entrypoint sleep curlimages/curl:latest infinity
#   docker cp infra/e2e/purchase-flow.sh e2e-driver:/purchase-flow.sh
#   docker exec -e ADMIN_USER -e ADMIN_PASS e2e-driver sh /purchase-flow.sh
#
# CREDENTIALS COME FROM THE ENVIRONMENT AND ARE NEVER WRITTEN HERE. The
# bootstrap administrator's username and password live in git-ignored
# infra/.env; pass them with `docker exec -e`, which keeps them off disk inside
# the container and out of this file. Rule 6.

set -u

BASE="${BASE:-http://api-gateway:8090}"
ADMIN_USER="${ADMIN_USER:?set ADMIN_USER from BOOTSTRAP_ADMIN_USERNAME}"
ADMIN_PASS="${ADMIN_PASS:?set ADMIN_PASS from BOOTSTRAP_ADMIN_PASSWORD}"

# THE FORCED CHANGE REFUSES REUSE: posting the current password back answers
# 400 PASSWORD_UNCHANGED, "The new password must differ from the current one."
# So a second, different password is needed - and that makes the script
# non-idempotent unless it also knows to come back with the new one, because
# BootstrapAdminRunner only creates the administrator while internal_users is
# EMPTY. On a persisted pgdata volume the second run finds the password
# already changed and .env's value stale.
#
# So: derive a deterministic second password, try the .env one first, and fall
# back to it. No value is stored or written anywhere.
NEW_ADMIN_PASS="${NEW_ADMIN_PASS:-${ADMIN_PASS}-e2e}"
if [ "$NEW_ADMIN_PASS" = "$ADMIN_PASS" ]; then
    printf "NEW_ADMIN_PASS must differ from ADMIN_PASS; the server refuses reuse.\n"
    exit 2
fi

STAMP=$(date +%s)
SHOPPER_EMAIL="e2e-${STAMP}@example.test"
SHOPPER_PASS="e2e-shopper-${STAMP}"
PRODUCT_SLUG="e2e-kale-${STAMP}"

AUTH=""
IDEM=""
RESP_BODY=""
RESP_CODE=""
STEP=0

say() { STEP=$((STEP + 1)); printf '\n%2d. %s\n' "$STEP" "$1"; }
ok()  { printf '      ok: %s\n' "$1"; }
# A FAILURE MESSAGE MUST NOT PRINT A CREDENTIAL. The staff script's first
# version dumped the whole body, and a failure that happened to land while
# RESP_BODY held a login response printed a real access token and a real
# refresh token - the refresh token had to be revoked through /logout.
# Truncation alone would not have helped: a token is the FIRST field of a login
# response, so the head is exactly the part to hide.
redact() {
    printf '%s' "$1" \
        | sed 's/"\(accessToken\|refreshToken\|token\|secret\|password\)":"[^"]*"/"\1":"[REDACTED]"/g' \
        | cut -c1-400
}
die() {
    printf '      FAILED: %s\n        status %s\n        body   %s\n' \
        "$1" "$RESP_CODE" "$(redact "$RESP_BODY")"
    exit 1
}

# One request. Body optional; AUTH and IDEM are applied when set.
call() {
    _m="$1"; _p="$2"; _b="${3:-}"
    set -- -s -X "$_m" -o /tmp/e2e-body -w '%{http_code}' -H 'Content-Type: application/json'
    [ -n "$AUTH" ] && set -- "$@" -H "Authorization: Bearer $AUTH"
    [ -n "$IDEM" ] && set -- "$@" -H "Idempotency-Key: $IDEM"
    [ -n "$_b" ] && set -- "$@" --data "$_b"
    RESP_CODE=$(curl "$@" "$BASE$_p")
    RESP_BODY=$(cat /tmp/e2e-body 2>/dev/null)
}

# First value of a string field. Adequate for ids and tokens; not a JSON parser.
field() { printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | cut -d'"' -f4; }

# First value of a numeric field.
number() {
    printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" \
        | sed 's/.*: *//' | tr -d '"'
}

expect() { [ "$RESP_CODE" = "$1" ] || die "expected $1"; }

printf 'E2E-01 against %s\n' "$BASE"

# ---------------------------------------------------------------- staff setup
say 'Internal login (bootstrap administrator)'
AUTH=""
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}"
if [ "$RESP_CODE" != "200" ]; then
    # A previous run already changed it. Worth distinguishing from a wrong
    # password: the second attempt either works or it does not.
    ok "the bootstrap password was refused; trying the post-change one"
    call POST /api/v1/auth/internal/login \
        "{\"username\":\"$ADMIN_USER\",\"password\":\"$NEW_ADMIN_PASS\"}"
    [ "$RESP_CODE" = "200" ] || die "neither password works; reset pgdata or fix BOOTSTRAP_ADMIN_*"
    ADMIN_PASS="$NEW_ADMIN_PASS"
fi
AUTH=$(field "$RESP_BODY" accessToken)
[ -n "$AUTH" ] || die 'no accessToken in the login response'
MUST_CHANGE=$(number "$RESP_BODY" mustChangePassword)
ok "token acquired; mustChangePassword=$MUST_CHANGE"

# The administrator constructor sets must_change_password unconditionally, so
# this is EVERY internal user's first login rather than a fresh-database edge
# case (v11.19). The scoped token it issues carries no roles or perms at all and
# answers 403 on a dashboard endpoint -- authenticated, without authority.
if [ "$MUST_CHANGE" = "true" ]; then
    say 'Forced password change (the scoped token has no perms at all)'
    call POST /api/v1/auth/internal/password "{\"newPassword\":\"$NEW_ADMIN_PASS\"}"
    expect 204
    ok 'password changed; signing in again for a full token'

    AUTH=""
    call POST /api/v1/auth/internal/login \
        "{\"username\":\"$ADMIN_USER\",\"password\":\"$NEW_ADMIN_PASS\"}"
    expect 200
    AUTH=$(field "$RESP_BODY" accessToken)
    ok 'full token acquired'
fi

say 'Read the seeded unit codes'
call GET /api/v1/admin/units
expect 200
UNIT=$(field "$RESP_BODY" code)
[ -n "$UNIT" ] || die 'no unit codes; products.unit_code is NOT NULL with an FK'
ok "unit=$UNIT"

# USD rather than VND, deliberately. The dev catalogue's only product is
# VND-priced and VND cannot settle through PayPal -- measured, v11.74 -- so a
# USD product here serves E2E-02 as well and saves TASK-184 its first attempt,
# which docs/e2e-scenarios.md P5 warns about explicitly.
say 'Create a published product with one variant (USD, so E2E-02 can reuse it)'
call POST /api/v1/admin/products "$(cat <<JSON
{"name":"E2E Kale $STAMP","slug":"$PRODUCT_SLUG",
 "description":"Created by purchase-flow.sh",
 "unitCode":"$UNIT",
 "variants":[{"sku":"E2E-$STAMP","name":"500g","price":"12.50",
              "currency":"USD","isDefault":true}]}
JSON
)"
expect 201
PRODUCT_ID=$(field "$RESP_BODY" id)
VARIANT_ID=$(printf '%s' "$RESP_BODY" | tr '{},' '\n\n\n' | grep -m2 '"id"' | tail -1 | cut -d'"' -f4)
[ -n "$PRODUCT_ID" ] || die 'no product id'
ok "product=$PRODUCT_ID variant=$VARIANT_ID"

say 'Publish it (it is invisible to the storefront until published)'
call POST "/api/v1/admin/products/$PRODUCT_ID/publish"
case "$RESP_CODE" in 200|204) ok 'published' ;; *) die 'expected 200 or 204' ;; esac

# Stock starts at ZERO and only this endpoint changes it (v11.22). warehouseId
# is omitted on purpose: absent means the only warehouse, which is the
# single-warehouse case the project runs.
# THE INVENTORY ROW ARRIVES BY KAFKA, NOT WITH THE VARIANT. catalog-service
# writes the product and an outbox row in one transaction; the OUTBOX RELAY
# publishes it to product-events; inventory-service's ProductEventListener
# calls ensureStockRows. So a brand-new variant has NO inventory row for a
# second or two, and POST /admin/stock/adjust answers
# 404 RESOURCE_NOT_FOUND 'Inventory not found' - which reads exactly like the
# VARIANT not existing. Measured: this is what fails a run that adjusts stock
# immediately after creating the product.
#
# It is also an end-to-end exercise of TASK-216's claim: the relay that
# publishes this event is the one that was changed, so a broken claim stalls
# here rather than anywhere obvious.
say 'Wait for the inventory row (created by a Kafka consumer, not by catalog)'
i=0
STOCK_ROW=''
while [ $i -lt 30 ]; do
    call GET "/api/v1/admin/stock/$VARIANT_ID"
    # 200 IS NOT THE SIGNAL. forVariant returns a LIST, so a variant with no
    # inventory row answers 200 [] - and the first version of this check read
    # that as ready, passed at 0s, and let the adjust 404 one line later.
    # Same shape as v11.40: GET /me/addresses answers 200 [] in exactly the
    # window POST /me/addresses 404s. Require a row, not a status.
    case "$RESP_CODE:$RESP_BODY" in
        200:*quantityOnHand*) STOCK_ROW="yes"; break ;;
    esac
    i=$((i + 1))
    sleep 1
done
[ -n "$STOCK_ROW" ] || die 'no inventory row; check the relay published to product-events and inventory consumed it'
ok "inventory row present after ${i}s"

say 'Receive stock (it starts at zero; nothing else writes it)'
call POST /api/v1/admin/stock/adjust \
    "{\"variantId\":\"$VARIANT_ID\",\"type\":\"RECEIPT\",\"quantity\":100,\"reason\":\"E2E-01 setup\"}"
case "$RESP_CODE" in 200|201|204) ok '100 units received' ;; *) die 'expected 2xx' ;; esac

# ------------------------------------------------------------- shopper's flow
say 'Register a customer (no tokens are returned; the client signs in after)'
AUTH=""
call POST /api/v1/auth/customers/register \
    "{\"email\":\"$SHOPPER_EMAIL\",\"password\":\"$SHOPPER_PASS\",\"fullName\":\"E2E Shopper\"}"
expect 201
ok "registered $SHOPPER_EMAIL"

say 'Sign in'
call POST /api/v1/auth/customers/login \
    "{\"email\":\"$SHOPPER_EMAIL\",\"password\":\"$SHOPPER_PASS\"}"
expect 200
AUTH=$(field "$RESP_BODY" accessToken)
[ -n "$AUTH" ] || die 'no accessToken'
ok 'signed in'

# The profile row arrives by Kafka ~1-2s after registration (TASK-081). In that
# window POST /me/addresses 404s while GET /me/addresses answers 200 [] -- the
# one RETRYABLE 404 in this system (v11.40), so it is waited for rather than
# treated as "you have no account".
say 'Wait for the profile row to arrive over Kafka'
PROFILE=""
i=0
while [ $i -lt 30 ]; do
    call GET /api/v1/customers/me
    if [ "$RESP_CODE" = "200" ]; then PROFILE="yes"; break; fi
    i=$((i + 1))
    sleep 1
done
[ -n "$PROFILE" ] || die 'profile never arrived; check customer-service consumed CustomerRegistered'
ok "profile present after ${i}s"

# sort is OMITTED, never defaulted: the service picks `relevance` when searching
# and `name` when browsing, and sending sort=name returns searches
# alphabetically with every result still plausible (v11.33).
say 'Search the shop (sort omitted on purpose)'
call GET "/api/v1/shop/products?q=Kale"
expect 200
printf '%s' "$RESP_BODY" | grep -q "$PRODUCT_SLUG" || die 'the published product is not in the search results'
ok 'found by search'

say 'Open the product page (404, not 403, when unpublished)'
call GET "/api/v1/shop/products/$PRODUCT_SLUG"
expect 200
ok 'product page served'

# POST ADDS a quantity where PATCH SETS one, and past the 999 cap both answer
# QUANTITY_LIMIT while the ADD has already clamped the line (v11.35). A cart
# write touches THREE services -- internal-identity over REST for a service
# token, catalog AND inventory over gRPC -- and a missing one of the three is
# 503 UPSTREAM_UNAVAILABLE exactly like the other two; only the log names which.
say 'Add to cart (touches catalog + inventory over gRPC and identity over REST)'
call POST /api/v1/cart/items "{\"variantId\":\"$VARIANT_ID\",\"quantity\":2}"
case "$RESP_CODE" in 200|201) ok 'line added' ;; 503) die 'UPSTREAM_UNAVAILABLE - read the log; it names which of the three' ;; *) die 'expected 200 or 201' ;; esac
UNIT_PRICE=$(number "$RESP_BODY" unitPrice)
ok "unitPrice as the server states it: $UNIT_PRICE"

# List endpoints return zero-padded STRINGS ("01"); the ward RESOLVE endpoint
# returns NUMBERS (1). Comparing one against the other fails silently (v11.37).
# There is no district level -- three tiers, abolished in 2025.
say 'Read the address hierarchy (three tiers; there is no district level)'
# PROVINCES ARE NESTED UNDER A COUNTRY. The path is
# /api/v1/addresses/countries/{code}/provinces, not /api/v1/addresses/provinces -
# which answers 404, not 400, so it reads as 'no provinces' rather than 'wrong
# path'. docs/e2e-scenarios.md step 7 had the short form too; corrected there.
call GET /api/v1/addresses/countries/VN/provinces
expect 200
PROVINCE=$(field "$RESP_BODY" code)
[ -n "$PROVINCE" ] || die 'no provinces; the dev fixture may not have loaded'
call GET "/api/v1/addresses/provinces/$PROVINCE/wards"
expect 200
WARD=$(field "$RESP_BODY" code)
[ -n "$WARD" ] || die "no wards under province $PROVINCE"
ok "province=$PROVINCE ward=$WARD"

say 'Create a shipping address (address-service validates ward_code on write)'
call POST /api/v1/customers/me/addresses "$(cat <<JSON
{"recipientName":"E2E Shopper","phone":"0900000000",
 "line1":"1 Test Street",
 "wardCode":$(printf '%s' "$WARD" | sed 's/^0*//'),
 "provinceCode":$(printf '%s' "$PROVINCE" | sed 's/^0*//'),
 "countryCode":"VN","isDefault":true}
JSON
)"
expect 201
ADDRESS_ID=$(field "$RESP_BODY" id)
[ -n "$ADDRESS_ID" ] || die 'no address id'
ok "address=$ADDRESS_ID"

# 201 CREATES and 200 REPLAYS the original order with an identical body, so
# treating only 201 as success shows an error for an order that exists
# (v11.37). expectedPrices must pass through UNPARSED: the server compares with
# compareTo, so 12.5 and 12.5000 are a real difference (v9.7).
say 'Place the order with Cash on Delivery'
IDEM="e2e-$STAMP"
call POST /api/v1/orders "$(cat <<JSON
{"addressId":"$ADDRESS_ID","paymentMethod":"COD",
 "expectedPrices":[{"variantId":"$VARIANT_ID","unitPrice":"$UNIT_PRICE"}]}
JSON
)"
case "$RESP_CODE" in
    201) ok 'order created' ;;
    200) ok 'order replayed by idempotency key - same body, also success' ;;
    409) die 'a checkout rejection; the CODE is the only signal and six of the eight are CART problems' ;;
    *)   die 'expected 201 or 200' ;;
esac
IDEM=""
ORDER_ID=$(field "$RESP_BODY" id)
ORDER_NUMBER=$(field "$RESP_BODY" orderNumber)
ok "order=$ORDER_NUMBER ($ORDER_ID)"

printf '\n--- E2E-01 reached a placed order. ---\n'
printf 'order id     : %s\n' "$ORDER_ID"
printf 'order number : %s\n' "$ORDER_NUMBER"
printf 'variant id   : %s\n' "$VARIANT_ID"
printf 'shopper      : %s\n' "$SHOPPER_EMAIL"
printf '\nThe remaining steps are staff-side; run purchase-flow-staff.sh with\n'
printf 'ORDER_ID set, or drive them from the dashboard.\n'
