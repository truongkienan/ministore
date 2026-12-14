#!/bin/sh
# E2E-03, failure and compensation -- TASK-187.
#
#   docker exec -e ADMIN_USER -e ADMIN_PASS e2e-driver sh /failure-scenarios.sh
#
# WHAT A FAILURE TEST HAS TO PROVE, beyond "it returned an error". Each scenario
# here asserts the REFUSAL and then the STATE afterwards, because a refusal that
# leaves a reservation behind is worse than one that fails loudly: the order is
# gone and the stock is still held.
#
# Scenarios needing PayPal - payment failure and payment timeout - are NOT here.
# They need a sandbox payer approval, which is TASK-184's blocker; see the
# TASK-187 status in task_list.md.

set -u

BASE="${BASE:-http://api-gateway:8090}"
ADMIN_USER="${ADMIN_USER:?set ADMIN_USER}"
ADMIN_PASS="${ADMIN_PASS:?set ADMIN_PASS}"

STAMP=$(date +%s)
SHOPPER="e2e-fail-$STAMP@example.test"
SHOPPER_PASS="e2e-fail-pass-$STAMP"

AUTH=""
RESP_BODY=""
RESP_CODE=""
STEP=0

say() { STEP=$((STEP + 1)); printf '\n%2d. %s\n' "$STEP" "$1"; }
ok()  { printf '      ok: %s\n' "$1"; }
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

call() {
    _m="$1"; _p="$2"; _b="${3:-}"
    set -- -s -X "$_m" -o /tmp/fail -w '%{http_code}' -H 'Content-Type: application/json'
    [ -n "$AUTH" ] && set -- "$@" -H "Authorization: Bearer $AUTH"
    [ -n "${IDEM:-}" ] && set -- "$@" -H "Idempotency-Key: $IDEM"
    [ -n "$_b" ] && set -- "$@" --data "$_b"
    RESP_CODE=$(curl "$@" "$BASE$_p")
    RESP_BODY=$(cat /tmp/fail 2>/dev/null)
}

field() { printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | cut -d'"' -f4; }
code_is() { printf '%s' "$RESP_BODY" | grep -q "\"code\"[[:space:]]*:[[:space:]]*\"$1\""; }
stock_of() {
    call GET "/api/v1/admin/stock/$1"
    printf '%s' "$RESP_BODY" | tr '{},' '\n\n\n' | grep -m1 quantityReserved | sed 's/.*: *//'
}

printf 'E2E-03 against %s\n' "$BASE"

# ----------------------------------------------------------------- the set-up
say 'Administrator: create a published product with exactly 3 units'
AUTH=""
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}"
[ "$RESP_CODE" = "200" ] || die 'admin login failed'
ADMIN_TOKEN=$(field "$RESP_BODY" accessToken)
AUTH="$ADMIN_TOKEN"
RESP_BODY=""

call GET /api/v1/admin/units
UNIT=$(field "$RESP_BODY" code)
call POST /api/v1/admin/products "$(cat <<JSON
{"name":"E2E Scarce $STAMP","slug":"e2e-scarce-$STAMP","description":"E2E-03",
 "unitCode":"$UNIT",
 "variants":[{"sku":"SCARCE-$STAMP","name":"unit","price":"9.00",
              "currency":"USD","isDefault":true}]}
JSON
)"
[ "$RESP_CODE" = "201" ] || die 'product creation failed'
PRODUCT=$(field "$RESP_BODY" id)
VARIANT=$(printf '%s' "$RESP_BODY" | tr '{},' '\n\n\n' | grep -m2 '"id"' | tail -1 | cut -d'"' -f4)
call POST "/api/v1/admin/products/$PRODUCT/publish"
i=0
while [ $i -lt 30 ]; do
    call GET "/api/v1/admin/stock/$VARIANT"
    case "$RESP_CODE:$RESP_BODY" in 200:*quantityOnHand*) break ;; esac
    i=$((i + 1)); sleep 1
done
call POST /api/v1/admin/stock/adjust \
    "{\"variantId\":\"$VARIANT\",\"type\":\"RECEIPT\",\"quantity\":3,\"reason\":\"E2E-03 setup\"}"
case "$RESP_CODE" in 200|201|204) ;; *) die 'stock receipt failed' ;; esac
ok "variant $VARIANT holds 3 units"

say 'A shopper registers, signs in and waits for the profile'
AUTH=""
call POST /api/v1/auth/customers/register \
    "{\"email\":\"$SHOPPER\",\"password\":\"$SHOPPER_PASS\",\"fullName\":\"E2E Fail\"}"
[ "$RESP_CODE" = "201" ] || die 'registration failed'
call POST /api/v1/auth/customers/login \
    "{\"email\":\"$SHOPPER\",\"password\":\"$SHOPPER_PASS\"}"
[ "$RESP_CODE" = "200" ] || die 'login failed'
AUTH=$(field "$RESP_BODY" accessToken)
i=0
while [ $i -lt 30 ]; do
    call GET /api/v1/customers/me
    [ "$RESP_CODE" = "200" ] && break
    i=$((i + 1)); sleep 1
done
[ "$RESP_CODE" = "200" ] || die 'the profile never arrived'
call GET /api/v1/addresses/countries/VN/provinces
PROVINCE=$(field "$RESP_BODY" code)
call GET "/api/v1/addresses/provinces/$PROVINCE/wards"
WARD=$(field "$RESP_BODY" code)
call POST /api/v1/customers/me/addresses "$(cat <<JSON
{"recipientName":"E2E Fail","phone":"0900000000","line1":"1 Test Street",
 "wardCode":$(printf '%s' "$WARD" | sed 's/^0*//'),
 "provinceCode":$(printf '%s' "$PROVINCE" | sed 's/^0*//'),
 "countryCode":"VN","isDefault":true}
JSON
)"
[ "$RESP_CODE" = "201" ] || die 'address creation failed'
ADDRESS=$(field "$RESP_BODY" id)
ok "shopper ready, address $ADDRESS"

# ------------------------------------------------- 1. out-of-stock at checkout
# The cart ACCEPTS more than stock; the refusal happens at CHECKOUT. That split
# is deliberate - a shopper may add to a cart and come back later - and it is
# why this scenario cannot be tested at the add-to-cart boundary.
say 'Out-of-stock: add 5 of 3 to the cart, which is allowed'
call POST /api/v1/cart/items "{\"variantId\":\"$VARIANT\",\"quantity\":5}"
case "$RESP_CODE" in 200|201) ok 'cart accepted 5' ;; *) die 'add to cart failed' ;; esac
UNIT_PRICE=$(printf '%s' "$RESP_BODY" | tr '{},' '\n\n\n' | grep -m1 unitPrice | sed 's/.*: *//' | tr -d '"')

say 'Out-of-stock: checkout is refused with INSUFFICIENT_STOCK'
IDEM="e2e-oos-$STAMP"
call POST /api/v1/orders "$(cat <<JSON
{"addressId":"$ADDRESS","paymentMethod":"COD",
 "expectedPrices":[{"variantId":"$VARIANT","unitPrice":"$UNIT_PRICE"}]}
JSON
)"
IDEM=""
[ "$RESP_CODE" = "409" ] || die "expected 409, got $RESP_CODE"
code_is INSUFFICIENT_STOCK || die 'expected code INSUFFICIENT_STOCK'
ok '409 INSUFFICIENT_STOCK - and the code is the only signal; there are no fieldErrors'

say 'Out-of-stock: nothing was reserved'
AUTH="$ADMIN_TOKEN"
RESERVED=$(stock_of "$VARIANT")
[ "$RESERVED" = "0" ] || die "a refused checkout reserved $RESERVED units"
ok 'reserved=0 - the refusal held nothing'

# ------------------------------------------------- 2. customer cancellation
say 'Cancellation: reduce the cart to 2 and place the order'
AUTH=""
call POST /api/v1/auth/customers/login \
    "{\"email\":\"$SHOPPER\",\"password\":\"$SHOPPER_PASS\"}"
AUTH=$(field "$RESP_BODY" accessToken)
# THE CART IS KEYED BY variantId, NOT BY A LINE ID. CartLineResponse has no
# `id` field at all and the path is /items/{variantId} - consistent with the
# cart being a Redis hash whose field IS the variant (v11.35's HINCRBY note).
# Looking for a line id produced /api/v1/cart/items/ with an empty segment and
# a 404 ENDPOINT_NOT_FOUND, which reads as a missing endpoint rather than a
# missing id.
call PATCH "/api/v1/cart/items/$VARIANT" '{"quantity":2}'
case "$RESP_CODE" in 200|204) ;; *) die 'could not set the quantity to 2' ;; esac
IDEM="e2e-cancel-$STAMP"
call POST /api/v1/orders "$(cat <<JSON
{"addressId":"$ADDRESS","paymentMethod":"COD",
 "expectedPrices":[{"variantId":"$VARIANT","unitPrice":"$UNIT_PRICE"}]}
JSON
)"
IDEM=""
case "$RESP_CODE" in 200|201) ;; *) die "order creation failed with $RESP_CODE" ;; esac
ORDER=$(field "$RESP_BODY" id)
ok "order $ORDER placed"

say 'Cancellation: 2 units are held'
AUTH="$ADMIN_TOKEN"
i=0
while [ $i -lt 20 ]; do
    RESERVED=$(stock_of "$VARIANT")
    [ "$RESERVED" = "2" ] && break
    i=$((i + 1)); sleep 1
done
[ "$RESERVED" = "2" ] || die "expected 2 reserved, got $RESERVED"
ok "reserved=2 after ${i}s"

say 'Cancellation: the customer cancels'
AUTH=""
call POST /api/v1/auth/customers/login \
    "{\"email\":\"$SHOPPER\",\"password\":\"$SHOPPER_PASS\"}"
AUTH=$(field "$RESP_BODY" accessToken)
call POST "/api/v1/orders/$ORDER/cancel" '{"reason":"E2E-03 customer cancellation"}'
case "$RESP_CODE" in 200|204) ok 'cancelled' ;; *) die "cancellation refused with $RESP_CODE" ;; esac

# THE COMPENSATION, which is the whole point of the scenario. The release
# travels by Kafka - OrderCancelled -> inventory's release() - so it is awaited
# rather than asserted immediately.
say 'Cancellation: the hold is released'
AUTH="$ADMIN_TOKEN"
i=0
while [ $i -lt 30 ]; do
    RESERVED=$(stock_of "$VARIANT")
    [ "$RESERVED" = "0" ] && break
    i=$((i + 1)); sleep 1
done
[ "$RESERVED" = "0" ] || die "the hold was not released: reserved=$RESERVED"
ok "reserved=0 after ${i}s - the compensation applied"

printf '\n--- E2E-03 complete (the scenarios that do not need PayPal). ---\n'
printf 'variant : %s\n' "$VARIANT"
printf 'order   : %s (cancelled)\n' "$ORDER"
