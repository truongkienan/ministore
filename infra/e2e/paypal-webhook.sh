#!/usr/bin/env bash
#
# TASK-184's webhook half: register a listener, then replay a genuine PayPal
# delivery against the local endpoint.
#
# ---------------------------------------------------------------------------
# WHY A REPLAY RATHER THAN A TUNNEL, AND WHY A REPLAY IS NOT A CHEAT.
# ---------------------------------------------------------------------------
# PayPal signs the exact bytes it transmits, and it transmits only to a
# publicly reachable URL. The signature cannot be fetched from the API at any
# price -- probed 2026-12-18: a stored webhook event exposes `self` and
# `resend` and no transmission sub-resource, so the five signed headers exist
# nowhere except in the delivery itself.
#
# That leaves two ways to get one. A TUNNEL exposes this machine's
# payment-service to the internet. A REPLAY exposes nothing: the delivery lands
# at a receiver, and the exact headers and bytes are then posted at the local
# endpoint by hand. Both produce the same thing for verification purposes --
# PayPal's /v1/notifications/verify-webhook-signature is asked about a
# transmission id, a timestamp, a signature and a body, and it neither knows
# nor cares which socket carried them. The replay is strictly the smaller
# exposure, so it is the one this script implements.
#
# ---------------------------------------------------------------------------
# WHAT IT IS NOT: A FORGERY HARNESS.
# ---------------------------------------------------------------------------
# Replaying requires a GENUINE signed delivery. Nothing here can manufacture
# one, and a forged signature is refused by PayPal itself -- measured, see
# PayPalWebhookVerifierLiveTest. If the capture directory holds anything other
# than a real delivery this script reports a refusal, which is the correct
# result rather than a failure of the script.
#
# Usage:
#   ./paypal-webhook.sh status
#   ./paypal-webhook.sh register <https-url>     # repoint the listener
#   ./paypal-webhook.sh replay <capture-dir>     # headers.txt + body.json
#
# A capture directory holds:
#   headers.txt  one "Name: value" per line, as the receiver recorded them
#   body.json    the response body EXACTLY as delivered, byte for byte
#
# ---------------------------------------------------------------------------
# HOW TO OBTAIN A CAPTURE, AND WHY THIS STEP IS NOT AUTOMATED.
# ---------------------------------------------------------------------------
# Routing a sandbox event to a receiver outside this machine is rule 5's second
# blocker in CLAUDE.md -- posting to a third-party service -- so it is the
# owner's decision, not a task's. The payload discloses a sandbox merchant id
# and a PayPal-generated @business.example.com address: no credential, no live
# account, no real person. That is a small exposure rather than none, which is
# why it is asked rather than assumed.
#
# The procedure, once that is decided:
#
#   1. Get a receiver URL that records full request headers and the raw body.
#   2. ./paypal-webhook.sh register https://<that-url>
#   3. Set PAYPAL_WEBHOOK_ID in infra/.env to the printed id; restart
#      payment-service, because PayPalProperties is bound at startup.
#   4. Cause an event. A partial refund needs no human and no checkout:
#        POST /v2/payments/captures/<capture-id>/refund
#      with {"amount":{"value":"1.00","currency_code":"USD"}} and a
#      PayPal-Request-Id. The event takes ~25 SECONDS to appear -- do not
#      conclude none was generated before then.
#   5. Save the receiver's headers and body into a directory, then:
#        ./paypal-webhook.sh replay <that-directory>
#
# THE ONE THING THAT MUST NOT BE GOT WRONG IS THE BODY. Save it byte for byte.
# The signature covers the exact JSON text, so a re-serialised or
# pretty-printed body -- equal in meaning, different in bytes -- verifies as
# FAILURE with nothing to indicate why (v11.80). Most receivers offer a "raw"
# download; use it, not the formatted view.
#
# AND A TUNNEL IS THE WORSE OPTION, not merely a different one. It would expose
# this machine's payment-service to the internet for the duration. The replay
# proves the same thing -- PayPal's verification endpoint is asked about a
# transmission id, a timestamp, a signature and a body, and neither knows nor
# cares which socket carried them.
#
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PAYMENT="${PAYMENT_BASE:-http://localhost:8099}"

set -a; . "$ROOT/infra/.env"; set +a

die() { echo "FAILED: $*" >&2; exit 1; }
note() { echo "  $*"; }

token() {
  curl -fsS -u "$PAYPAL_CLIENT_ID:$PAYPAL_CLIENT_SECRET" \
    -d grant_type=client_credentials "$PAYPAL_BASE_URL/v1/oauth2/token" \
    | python -c 'import sys,json; print(json.load(sys.stdin)["access_token"])'
}

cmd_status() {
  local tok; tok="$(token)" || die "could not mint a PayPal token"
  echo "Registered listeners:"
  curl -fsS -H "Authorization: Bearer $tok" \
    "$PAYPAL_BASE_URL/v1/notifications/webhooks" \
  | python -c '
import sys, json
hooks = json.load(sys.stdin).get("webhooks", [])
if not hooks:
    print("  (none) -- PAYPAL_WEBHOOK_ID cannot be set, so every webhook is refused")
for h in hooks:
    print("  %s  %s" % (h["id"], h["url"]))
    print("     events: %s" % ", ".join(e["name"] for e in h.get("event_types", [])))
'
  if [ -n "${PAYPAL_WEBHOOK_ID:-}" ]; then
    echo "infra/.env PAYPAL_WEBHOOK_ID = $PAYPAL_WEBHOOK_ID"
  else
    echo "infra/.env PAYPAL_WEBHOOK_ID is EMPTY -- every webhook is refused"
  fi
}

# PayPal does NOT verify that the URL responds -- measured 2026-12-18 with a
# URL on RFC 2606's reserved example.com, accepted outright. So a listener can
# be registered before any receiver exists, which is what makes the
# verification path testable without a deployment.
cmd_register() {
  local url="${1:-}"
  [ -n "$url" ] || die "usage: paypal-webhook.sh register <https-url>"
  case "$url" in https://*) ;; *) die "PayPal requires https" ;; esac

  local tok; tok="$(token)" || die "could not mint a PayPal token"
  local existing
  existing="$(curl -fsS -H "Authorization: Bearer $tok" \
    "$PAYPAL_BASE_URL/v1/notifications/webhooks" \
    | python -c 'import sys,json; h=json.load(sys.stdin).get("webhooks",[]); print(h[0]["id"] if h else "")')"

  if [ -n "$existing" ]; then
    note "repointing $existing at $url"
    curl -fsS -X PATCH -H "Authorization: Bearer $tok" -H 'Content-Type: application/json' \
      -d "[{\"op\":\"replace\",\"path\":\"/url\",\"value\":\"$url\"}]" \
      "$PAYPAL_BASE_URL/v1/notifications/webhooks/$existing" >/dev/null \
      || die "PATCH refused"
    echo "$existing"
  else
    note "creating a listener at $url"
    curl -fsS -X POST -H "Authorization: Bearer $tok" -H 'Content-Type: application/json' \
      -d "{\"url\":\"$url\",\"event_types\":[{\"name\":\"PAYMENT.CAPTURE.COMPLETED\"},{\"name\":\"PAYMENT.CAPTURE.DENIED\"},{\"name\":\"PAYMENT.CAPTURE.REFUNDED\"}]}" \
      "$PAYPAL_BASE_URL/v1/notifications/webhooks" \
      | python -c 'import sys,json; print(json.load(sys.stdin)["id"])'
  fi
  echo "Set PAYPAL_WEBHOOK_ID in infra/.env to the id above, then restart payment-service."
}

cmd_replay() {
  local dir="${1:-}"
  [ -n "$dir" ] || die "usage: paypal-webhook.sh replay <capture-dir>"
  [ -f "$dir/headers.txt" ] || die "$dir/headers.txt is missing"
  [ -f "$dir/body.json" ]  || die "$dir/body.json is missing"
  [ -n "${PAYPAL_WEBHOOK_ID:-}" ] || die "PAYPAL_WEBHOOK_ID is empty: every webhook is refused"

  # The five PayPal signs with. Anything else the receiver recorded is dropped:
  # a stray Host or Content-Length would be the receiver's, not PayPal's.
  local -a args=()
  local wanted="paypal-auth-algo paypal-cert-url paypal-transmission-id paypal-transmission-sig paypal-transmission-time"
  local found=0
  while IFS= read -r line; do
    local name lower value
    name="${line%%:*}"
    lower="$(echo "$name" | tr 'A-Z' 'a-z' | tr -d ' \r')"
    value="${line#*:}"
    value="${value# }"
    value="${value%$'\r'}"
    case " $wanted " in
      *" $lower "*) args+=(-H "$name: $value"); found=$((found+1)) ;;
    esac
  done < "$dir/headers.txt"

  [ "$found" -eq 5 ] || die "found $found of the 5 signed headers in $dir/headers.txt"
  note "replaying with all 5 signed headers, body $(wc -c < "$dir/body.json") bytes"

  # --data-binary, never -d: -d strips newlines, and the signature covers the
  # exact bytes. A body that differs by one whitespace character verifies as
  # FAILURE with nothing to say why (v11.80).
  local code
  code="$(curl -s -o "$dir/response.json" -w '%{http_code}' -X POST \
    -H 'Content-Type: application/json' "${args[@]}" \
    --data-binary @"$dir/body.json" \
    "$PAYMENT/api/v1/payments/paypal/webhook")"

  echo "  HTTP $code"
  echo "  body: $(cat "$dir/response.json")"

  case "$code" in
    200|202) echo "ACCEPTED -- payment-service verified the signature with PayPal." ;;
    401|403) die "REFUSED. Either the signature is not genuine, the body differs from
         what was delivered, or PAYPAL_WEBHOOK_ID does not match the listener
         that sent it. The verifier fails closed, so a refusal is the safe
         direction and names none of the three -- check payment-service's log." ;;
    *) die "unexpected status $code" ;;
  esac
}

case "${1:-}" in
  status)   cmd_status ;;
  register) shift; cmd_register "$@" ;;
  replay)   shift; cmd_replay "$@" ;;
  *) sed -n '/^# Usage:/,/^#$/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
