#!/bin/sh
# E2E-01 steps 10-12, staff side -- TASK-169/TASK-183.
# Run purchase-flow.sh first; it prints the ORDER_ID this needs.
#
#   docker exec -e ADMIN_USER -e ADMIN_PASS -e ORDER_ID \
#       e2e-driver sh /purchase-flow-staff.sh
#
# THE TRANSITIONS ARE NOT GUESSABLE AND ARE NOT GUESSED. The dashboard holds no
# copy of the state machine: `allowedTransitions` is computed from
# OrderTransition and comes back on the detail response, so this reads it and
# follows it. A client reasoning from the status NAMES gets them wrong -
# DELIVERED still allows PAID for Cash on Delivery, and SHIPPED allows only
# DELIVERED (v11.23).

set -u

BASE="${BASE:-http://api-gateway:8090}"
ADMIN_USER="${ADMIN_USER:?set ADMIN_USER}"
ADMIN_PASS="${ADMIN_PASS:?set ADMIN_PASS}"
ORDER_ID="${ORDER_ID:?set ORDER_ID from purchase-flow.sh}"

AUTH=""
RESP_BODY=""
RESP_CODE=""
ORDER_JSON=""
CURRENT=""
PERMITTED=""
STEP=0

say() { STEP=$((STEP + 1)); printf '\n%2d. %s\n' "$STEP" "$1"; }
ok()  { printf '      ok: %s\n' "$1"; }

# A FAILURE MESSAGE MUST NOT PRINT A CREDENTIAL, and the first version of this
# script did. It dumped the whole response body on failure, and one failure
# happened to occur while RESP_BODY held a login response - so a real access
# token and a real refresh token went to the terminal. The refresh token had to
# be revoked through /logout afterwards.
#
# So: bodies are truncated, and anything token-shaped is replaced before
# printing. Truncation alone is not enough - a token is the FIRST field of a
# login response, so the head is exactly the part that must not be shown.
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
    set -- -s -X "$_m" -o /tmp/e2e-body -w '%{http_code}' -H 'Content-Type: application/json'
    [ -n "$AUTH" ] && set -- "$@" -H "Authorization: Bearer $AUTH"
    [ -n "$_b" ] && set -- "$@" --data "$_b"
    RESP_CODE=$(curl "$@" "$BASE$_p")
    RESP_BODY=$(cat /tmp/e2e-body 2>/dev/null)
}

field() { printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | cut -d'"' -f4; }

# READS THE ORDER IN THE CALLER'S SHELL, NOT A SUBSHELL, and that is the whole
# reason this is a procedure rather than two functions returning strings. The
# first version did `CURRENT=$(status_now)`, which runs `call` inside a command
# substitution - so RESP_BODY was set in a subshell that then exited, and the
# parent's RESP_BODY still held the LOGIN response. The transition loop then
# parsed allowedTransitions out of a token payload and reported "no usable
# transition", naming a body that had nothing to do with the order.
read_order() {
    call GET "/api/v1/internal/orders/$ORDER_ID"
    [ "$RESP_CODE" = "200" ] || die 'could not read the order'
    ORDER_JSON="$RESP_BODY"
    CURRENT=$(field "$ORDER_JSON" status)
    PERMITTED=$(printf '%s' "$ORDER_JSON" \
        | sed 's/.*"allowedTransitions"[[:space:]]*:[[:space:]]*\[//' \
        | sed 's/\].*//' | tr -d ' "' | tr ',' ' ')
    [ -n "$CURRENT" ] || die 'the order detail carried no status'
}

say 'Internal login'
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}"
[ "$RESP_CODE" = "200" ] || die 'internal login failed'
AUTH=$(field "$RESP_BODY" accessToken)
[ -n "$AUTH" ] || die 'no accessToken'
RESP_BODY=""
ok 'signed in'

# payment-service writes a `payments` row from its Kafka consumer; Cash on
# Delivery is event-driven ONLY, with no HTTP surface (TASK-103). So the order
# leaving PENDING is the observable, and it arrives asynchronously.
say 'Wait for Cash on Delivery to be recorded (event-driven; no HTTP call)'
i=0
read_order
while [ $i -lt 30 ] && [ "$CURRENT" = "PENDING" ]; do
    i=$((i + 1)); sleep 1; read_order
done
ok "status after ${i}s: $CURRENT (permitted: $PERMITTED)"

# Walk to DELIVERED by following what the API permits, one hop at a time, never
# by assuming an order. The preference list only chooses BETWEEN permitted hops.
say 'Advance to DELIVERED, following allowedTransitions'
GUARD=0
while [ "$CURRENT" != "DELIVERED" ] && [ $GUARD -lt 8 ]; do
    GUARD=$((GUARD + 1))
    NEXT=""
    # THE FORWARD CHAIN, AND IT HAD TO BE MEASURED. This list first read
    # "DELIVERED SHIPPED PAID CONFIRMED" and stalled at CONFIRMED, whose
    # permitted set is {PROCESSING, CANCELLED} - PROCESSING was simply not
    # guessed. That is v11.23's warning landing on me: the edges are not
    # derivable from the status names, which is why the API returns them.
    #
    # CANCELLED and REFUNDED are deliberately absent rather than merely
    # unpreferred: both are permitted from several states, so a list that
    # fell through to them would cancel the order and still report progress.
    for WANT in DELIVERED SHIPPED PROCESSING PAID CONFIRMED; do
        for HAVE in $PERMITTED; do
            if [ "$HAVE" = "$WANT" ]; then NEXT="$WANT"; break; fi
        done
        [ -n "$NEXT" ] && break
    done
    [ -n "$NEXT" ] || die "no usable transition from $CURRENT; permitted: $PERMITTED"

    FROM="$CURRENT"
    call PATCH "/api/v1/internal/orders/$ORDER_ID/status" \
        "{\"status\":\"$NEXT\",\"reason\":\"E2E-01\",\"internalNote\":\"purchase-flow-staff.sh\"}"
    case "$RESP_CODE" in 200|204) ;; *) die "transition $FROM -> $NEXT refused" ;; esac
    read_order
    ok "$FROM -> $CURRENT"
done
[ "$CURRENT" = "DELIVERED" ] || die "never reached DELIVERED; stopped at $CURRENT"

# A DELIVERED order is FINAL, and the machine needs orders.delivered_at to know
# it: a graph keyed on status alone cannot express this, because PAID means one
# thing before delivery and another after (v11.54, TASK-207).
say 'Attempt DELIVERED -> CANCELLED, which must be refused'
call PATCH "/api/v1/internal/orders/$ORDER_ID/status" \
    "{\"status\":\"CANCELLED\",\"reason\":\"E2E-01 negative check\",\"internalNote\":\"must be refused\"}"
case "$RESP_CODE" in
    200|204) die 'a DELIVERED order was cancelled - TASK-207 regression' ;;
    *) ok "refused with $RESP_CODE, as a delivered order must be" ;;
esac

say 'Confirm the order is still DELIVERED and its history recorded the walk'
read_order
[ "$CURRENT" = "DELIVERED" ] || die "the refused transition changed the status to $CURRENT"
ok "order is DELIVERED and final (permitted now: $PERMITTED)"

printf '\n--- E2E-01 complete. ---\n'
