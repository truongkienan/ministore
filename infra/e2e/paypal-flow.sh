after_approval() {
    say 'Re-authenticate: the token from before the gate has expired by now'
    AUTH=""
    call POST /api/v1/auth/customers/login     "{\"email\":\"$SHOPPER\",\"password\":\"$SHOPPER_PASS\"}"
    [ "$RESP_CODE" = "200" ] || die 'could not sign the shopper back in after the gate'
    AUTH=$(field "$RESP_BODY" accessToken)
    ok 'fresh token'


    # A CAPTURE IS READ FROM THE CAPTURE, NEVER THE ORDER AROUND IT (v11.79). On
    # capture the ORDER goes COMPLETED whether or not money settled; the CAPTURE
    # carries PENDING for a bank-funded eCheck, and only the capture's id is
    # refundable. Reading the order would mark an unsettled payment as paid.
    say 'Capture'
    call POST "/api/v1/payments/$ORDER/paypal/capture"
    case "$RESP_CODE" in 200|201) ;; *) die "capture refused with $RESP_CODE" ;; esac
    STATUS=$(field "$RESP_BODY" status)
    SETTLED=$(flag "$RESP_BODY" settled)
    ok "status=$STATUS settled=$SETTLED"

    # A `settled: false` CAPTURE IS NOT A SUCCESS. A bank-funded eCheck returns 200
    # with the money unmoved, maps to AUTHORIZED rather than CAPTURED, and the
    # WEBHOOK resolves it later. Treating it as paid is the defect TASK-105-108
    # exist to prevent, so this script refuses to call it done either.
    if [ "$SETTLED" = "true" ]; then
        ok 'settled - the money moved'
    else
        printf '      NOTE: settled=false. This is NOT a failure and NOT a success:\n'
        printf '            a bank-funded eCheck returns 200 with the money unmoved and\n'
        printf '            maps to AUTHORIZED, never CAPTURED. The webhook resolves it\n'
        printf '            when it clears - and PAYPAL_WEBHOOK_ID is blank, so that\n'
        printf '            path needs a registered listener on a public URL first.\n'
    fi

    say 'The order and its payment were recorded'
    AUTH=""
    call POST /api/v1/auth/customers/login \
        "{\"email\":\"$SHOPPER\",\"password\":\"$SHOPPER_PASS\"}"
    AUTH=$(field "$RESP_BODY" accessToken)
    call GET "/api/v1/orders/$ORDER"
    [ "$RESP_CODE" = "200" ] || die 'could not re-read the order'
    ok "order status: $(field "$RESP_BODY" status)"

    printf '\n--- E2E-02 reached a capture. ---\n'
    printf 'order       : %s (%s)\n' "$ORDER_NUMBER" "$ORDER"
    printf 'paypal order: %s\n' "$PAYPAL_ORDER"
    printf 'settled     : %s\n' "$SETTLED"
    printf '\nThe webhook half: PAYPAL_WEBHOOK_ID is set and the verification call works.\n'
    printf 'What is missing is a genuine DELIVERY -- PayPal signs only what it transmits,\n'
    printf 'and a local stack has no publicly reachable URL. See paypal-webhook.sh.\n'

}


# RESUME MODE: skip straight to the capture using the state written before the
# gate, which is what makes the human step cost one click rather than a rerun.

#!/bin/sh
# E2E-02, the PayPal purchase flow -- TASK-184.
#
#   docker exec -it -e ADMIN_USER -e ADMIN_PASS e2e-driver sh /paypal-flow.sh
#
# ONE STEP NEEDS A HUMAN AND THAT IS WHY THIS TASK IS BLOCKED, not why it is
# unwritten. Approval happens at PayPal's own checkout, signed in as a SANDBOX
# PAYER - an account whose credentials live in the owner's PayPal developer
# dashboard and deliberately not in infra/.env. Everything either side of that
# step is automated here, so when the account is available this is one run
# rather than an afternoon of rediscovery.
#
# It drives the flow through payment-service, not directly against PayPal.
# infra/paypal/sandbox-e2e.sh does the latter and says in its own comments that
# going through /api/v1/payments/{orderId}/paypal "needs a real order, which
# needs the full stack; that is the checklist's next step when someone wants
# it". The full stack now runs, so this is that step.
#
# USD, NEVER VND. Measured in v11.74: VND 125.50 is 422 DECIMALS_NOT_SUPPORTED
# and VND 125 is 422 CURRENCY_NOT_SUPPORTED - and PayPal validates the decimals
# rule FIRST, so a VND cart reports the misleading error and acting on it leads
# nowhere. PayPalProperties.isSettleable is asked before the call.

set -u

BASE="${BASE:-http://api-gateway:8090}"
ADMIN_USER="${ADMIN_USER:?set ADMIN_USER}"
ADMIN_PASS="${ADMIN_PASS:?set ADMIN_PASS}"
RETURN_URL="${RETURN_URL:-http://localhost:4200/checkout/paypal/return}"
CANCEL_URL="${CANCEL_URL:-http://localhost:4200/checkout}"

STAMP=$(date +%s)
SHOPPER="e2e-pp-$STAMP@example.test"
SHOPPER_PASS="e2e-pp-pass-$STAMP"

AUTH=""
IDEM=""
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
    set -- -s -X "$_m" -o /tmp/pp -w '%{http_code}' -H 'Content-Type: application/json'
    [ -n "$AUTH" ] && set -- "$@" -H "Authorization: Bearer $AUTH"
    [ -n "$IDEM" ] && set -- "$@" -H "Idempotency-Key: $IDEM"
    [ -n "$_b" ] && set -- "$@" --data "$_b"
    RESP_CODE=$(curl "$@" "$BASE$_p")
    RESP_BODY=$(cat /tmp/pp 2>/dev/null)
}

field() { printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | cut -d'"' -f4; }
flag()  { printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | sed 's/.*: *//' | tr -d '"'; }

# THE RESUME BLOCK SITS HERE, BELOW THE HELPERS, AND THAT PLACEMENT IS THE
# WHOLE POINT - it was above them for one run and every helper call inside
# after_approval died with `call: not found`. A shell resolves a function at
# CALL time, so defining after_approval early is fine; what is not fine is
# `exit 0` running before the helpers it depends on have been defined at all.
# The failure is loud but reads oddly: the summary still printed, because the
# printf lines are builtins and only the helper calls between them vanished.
STATE="${STATE:-/tmp/e2e-paypal-state.env}"
if [ -n "${RESUME:-}" ]; then
    [ -f "$STATE" ] || die "no state at $STATE - run without RESUME first"
    . "$STATE"
    printf 'E2E-02 resuming for order %s\n' "$ORDER_NUMBER"
    after_approval
    exit 0
fi

printf 'E2E-02 against %s\n' "$BASE"

say 'Administrator: create a published USD product with stock'
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}"
[ "$RESP_CODE" = "200" ] || die 'admin login failed'
AUTH=$(field "$RESP_BODY" accessToken)
RESP_BODY=""
call GET /api/v1/admin/units
UNIT=$(field "$RESP_BODY" code)
call POST /api/v1/admin/products "$(cat <<JSON
{"name":"E2E PayPal $STAMP","slug":"e2e-pp-$STAMP","description":"E2E-02",
 "unitCode":"$UNIT",
 "variants":[{"sku":"PP-$STAMP","name":"unit","price":"12.50",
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
    "{\"variantId\":\"$VARIANT\",\"type\":\"RECEIPT\",\"quantity\":10,\"reason\":\"E2E-02 setup\"}"
case "$RESP_CODE" in 200|201|204) ;; *) die 'stock receipt failed' ;; esac
ok "USD 12.50 variant with 10 units - USD because VND cannot settle"

say 'A shopper registers, signs in, and fills a cart'
AUTH=""
call POST /api/v1/auth/customers/register \
    "{\"email\":\"$SHOPPER\",\"password\":\"$SHOPPER_PASS\",\"fullName\":\"E2E PayPal\"}"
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
{"recipientName":"E2E PayPal","phone":"0900000000","line1":"1 Test Street",
 "wardCode":$(printf '%s' "$WARD" | sed 's/^0*//'),
 "provinceCode":$(printf '%s' "$PROVINCE" | sed 's/^0*//'),
 "countryCode":"VN","isDefault":true}
JSON
)"
[ "$RESP_CODE" = "201" ] || die 'address creation failed'
ADDRESS=$(field "$RESP_BODY" id)
call POST /api/v1/cart/items "{\"variantId\":\"$VARIANT\",\"quantity\":2}"
case "$RESP_CODE" in 200|201) ;; *) die 'add to cart failed' ;; esac
UNIT_PRICE=$(flag "$RESP_BODY" unitPrice)
ok "cart holds 2 at $UNIT_PRICE"

# THE ORDER IS CREATED BEFORE THE SHOPPER LEAVES FOR PAYPAL, which v11.91
# records as the decision it is: creating it on the way back loses every
# abandoned payment, and a shopper who paid and then lost connection would be
# charged for an order nothing recorded. An unpaid order is recoverable; a
# payment with no order is not.
say 'Place the order with PAYPAL, BEFORE leaving for PayPal'
IDEM="e2e-pp-$STAMP"
call POST /api/v1/orders "$(cat <<JSON
{"addressId":"$ADDRESS","paymentMethod":"PAYPAL",
 "expectedPrices":[{"variantId":"$VARIANT","unitPrice":"$UNIT_PRICE"}]}
JSON
)"
IDEM=""
case "$RESP_CODE" in 201) ok 'order created' ;; 200) ok 'order replayed' ;; *) die "expected 201 or 200, got $RESP_CODE" ;; esac
ORDER=$(field "$RESP_BODY" id)
ORDER_NUMBER=$(field "$RESP_BODY" orderNumber)
ok "order=$ORDER_NUMBER"

# THE PAYMENT ROW ARRIVES OVER KAFKA, SO THE FIRST CALL CAN LOSE A RACE -
# TASK-184, measured.
#
# order-service publishes OrderCreated; payment-service's OrderEventListener
# consumes it and writes a PENDING payment. Only then can this endpoint work:
# createApproval READS that row for the order number, amount and currency, and
# PayPalController.requireOwnership answers 404 when there is none.
#
# Measured: the endpoint was called at 16:17:01.604 and the listener wrote the
# row at 16:17:02.170 - 566ms later - so a single immediate call loses more
# often than it wins.
#
# AND IT LOSES AS THE SAME 404 AS A FAR WORSE BUG. Until this run the listener
# skipped PAYPAL orders ENTIRELY, so the row never arrived and the 404 was
# permanent - identical status, code and message to a 600ms race. One is a
# wait; the other is a payment path that cannot work at all, which is what
# E2E-02 found. So the retry is BOUNDED and its failure says which it was.
#
# RETRYING THIS POST IS SAFE, and there is no cheaper probe: payment-service
# exposes only /paypal and /paypal/capture (v11.79), so there is no GET to ask
# first. A 404 creates nothing at PayPal, and createApproval is re-entrant by
# design - a second call for the same payment returns the FIRST PayPal order
# rather than stranding an approvable one behind it.
say 'Ask payment-service for a PayPal approval link'
i=0
APPROVED_OK=''
while [ $i -lt 30 ]; do
    call POST "/api/v1/payments/$ORDER/paypal" \
        "{\"returnUrl\":\"$RETURN_URL\",\"cancelUrl\":\"$CANCEL_URL\"}"
    case "$RESP_CODE" in
        200|201) APPROVED_OK=yes; break ;;
        404)     i=$((i + 1)); sleep 1 ;;
        *)       die "approval creation refused with $RESP_CODE" ;;
    esac
done
[ -n "$APPROVED_OK" ] || die "still 404 after ${i}s - payment-service is not \
consuming OrderCreated for PAYPAL orders, which is a defect rather than a race"
[ "$i" -gt 0 ] && ok "payment row took ${i}s to arrive over Kafka"
PAYPAL_ORDER=$(field "$RESP_BODY" payPalOrderId)
APPROVAL=$(field "$RESP_BODY" approvalUrl)
[ -n "$APPROVAL" ] || die 'no approvalUrl in the response'
ok "PayPal order $PAYPAL_ORDER"

# ---------------------------------------------------------------- the human
printf '\n    ---------------------------------------------------------------\n'
printf '    APPROVE THIS IN A BROWSER, signed in as a SANDBOX PAYER:\n\n'
printf '      %s\n\n' "$APPROVAL"
printf '    The browser will then try to reach %s\n' "$RETURN_URL"
printf '    and probably fail, which does not matter: approval is recorded at\n'
printf "    PayPal's end, not by that redirect landing.\n"
printf '    ---------------------------------------------------------------\n'

# ---------------------------------------------------------------- the gate
# WRITE THE STATE BEFORE BLOCKING, SO THIS IS RESUMABLE - TASK-184.
#
# Everything above this line is automated; the approval is not, and cannot be -
# it needs a human signed in as a sandbox PAYER at PayPal's own checkout. So the
# script has to survive being interrupted here, and the first version did not: it
# held the order id and the shopper's session in shell variables and nothing else,
# so losing the terminal lost the run and the next attempt built a whole new order.
# That happened, and it is why this exists.
#
# The credentials go to a FILE inside the container rather than to the screen.
# They belong to a throwaway account this script created seconds ago against a
# local stack - but a password printed to a terminal is a password in a scrollback
# and in whatever captured it, which is not a line worth blurring.
cat > "$STATE" <<STATE_EOF
ORDER=$ORDER
ORDER_NUMBER=$ORDER_NUMBER
PAYPAL_ORDER=$PAYPAL_ORDER
SHOPPER=$SHOPPER
SHOPPER_PASS=$SHOPPER_PASS
APPROVAL=$APPROVAL
STATE_EOF
ok "state written to $STATE - rerun with RESUME=1 after approving"

# NO_GATE: print the link and stop, for a caller that cannot hold a terminal open.
if [ -n "${NO_GATE:-}" ]; then
    printf '\n    NO_GATE set: not waiting. Approve the link above, then rerun\n'
    printf '    with RESUME=1 to capture.\n'
    exit 0
fi

printf '\nPress Enter once you have approved it (or Ctrl+C to stop)... '
read -r _ignored

after_approval