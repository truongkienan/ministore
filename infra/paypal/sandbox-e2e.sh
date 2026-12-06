#!/usr/bin/env bash
# Manual PayPal sandbox end-to-end: create -> you approve in a browser -> capture.
# TASK-109's "manual sandbox end-to-end checklist". See docs/testing.md.
#
# THIS IS THE ONE STEP NO AUTOMATED TEST CAN PERFORM. Approval needs a human
# signing into a sandbox payer account at PayPal's own checkout, so the whole
# of Phase 10 is tested around it: PayPalOrdersClientTest covers create and the
# refusals, PayPalWebhookApiTest covers the webhook with a mocked verifier, and
# this covers the join between them against the real thing.
#
# It talks to PayPal DIRECTLY, not through payment-service. That is deliberate
# for now -- it proves the account and the flow without needing eleven services
# up. Driving it through /api/v1/payments/{orderId}/paypal needs a real order,
# which needs the full stack; that is the checklist's next step when someone
# wants it.
#
# Usage:  bash infra/paypal/sandbox-e2e.sh [amount] [currency]
# Default: 125.50 USD
#
# USD or EUR only. VND is NOT settleable by this account, and the error you get
# first is the misleading one -- see docs/architecture.md.

set -u
cd /f/Projects/ministore
set -a; source infra/.env; set +a

AMOUNT="${1:-125.50}"
CURRENCY="${2:-USD}"
REFERENCE="manual-check-$(date +%s)"

api() { curl -s -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" "$@"; }

echo "Getting a token..."
TOKEN=$(curl -s -u "$PAYPAL_CLIENT_ID:$PAYPAL_CLIENT_SECRET" \
  -d grant_type=client_credentials "$PAYPAL_BASE_URL/v1/oauth2/token" \
  | tr ',' '\n' | grep access_token | cut -d'"' -f4)
[ -z "$TOKEN" ] && { echo "FAILED: no token. Check PAYPAL_CLIENT_ID/SECRET in infra/.env"; exit 1; }
echo "  ok (${#TOKEN} chars)"

echo
echo "Creating an order for $AMOUNT $CURRENCY..."
CREATED=$(api -X POST -d "{
  \"intent\": \"CAPTURE\",
  \"purchase_units\": [{
    \"reference_id\": \"$REFERENCE\",
    \"amount\": {\"currency_code\": \"$CURRENCY\", \"value\": \"$AMOUNT\"}
  }],
  \"payment_source\": {\"paypal\": {\"experience_context\": {
    \"return_url\": \"http://localhost:4200/checkout/paypal/return\",
    \"cancel_url\": \"http://localhost:4200/checkout/paypal/cancel\"
  }}}
}" "$PAYPAL_BASE_URL/v2/checkout/orders")

ORDER=$(echo "$CREATED" | tr ',' '\n' | grep '"id"' | head -1 | cut -d'"' -f4)
if [ -z "$ORDER" ]; then
  echo "FAILED to create. PayPal said:"
  echo "$CREATED" | tr ',' '\n' | grep -E '"issue"|"description"|"name"' | head -4
  exit 1
fi

# `payer-action`, NOT `approve` -- sending experience_context renames the link.
LINK=$(echo "$CREATED" | tr '{' '\n' | grep -A2 'checkoutnow' | grep -oE 'https://[^"]+checkoutnow[^"]*' | head -1)

echo "  order:  $ORDER"
echo "  status: $(echo "$CREATED" | tr ',' '\n' | grep '"status"' | head -1 | cut -d'"' -f4)"
echo
echo "================================================================"
echo " 1. Open this in a PRIVATE/INCOGNITO window:"
echo
echo "    $LINK"
echo
echo " 2. Sign in with your SANDBOX PERSONAL account"
echo "    (developer.paypal.com -> Testing Tools -> Sandbox accounts,"
echo "     the one of type Personal, not Business)"
echo
echo " 3. Click through to Pay Now."
echo
echo "    The browser will then try to reach localhost:4200 and probably"
echo "    fail -- that is EXPECTED and harmless. The client's return page"
echo "    is TASK-129's work. Approval is already recorded at PayPal."
echo "================================================================"
echo
printf "Press Enter once you have approved it (or Ctrl+C to stop)... "
read -r _

echo
echo "Checking the order status..."
STATUS=$(api "$PAYPAL_BASE_URL/v2/checkout/orders/$ORDER" | tr ',' '\n' | grep '"status"' | head -1 | cut -d'"' -f4)
echo "  status: $STATUS"

if [ "$STATUS" != "APPROVED" ]; then
  echo
  echo "Not APPROVED yet, so a capture would be 422 ORDER_NOT_APPROVED."
  echo "Finish the approval in the browser and re-run just the capture:"
  echo
  echo "  curl -X POST -H \"Authorization: Bearer \$TOKEN\" \\"
  echo "    \"\$PAYPAL_BASE_URL/v2/checkout/orders/$ORDER/capture\""
  exit 1
fi

echo
echo "Capturing..."
CAPTURED=$(api -X POST -H "PayPal-Request-Id: $REFERENCE" \
  "$PAYPAL_BASE_URL/v2/checkout/orders/$ORDER/capture")

# Parsed as JSON rather than by grepping for quoted keys. The first version
# used `grep '"status"'` after `tr '{' '\n'` and printed the capture ID in the
# capture-status slot: the nesting defeats a line-oriented match, and the two
# keys are called the same thing at three different depths.
echo "$CAPTURED" | python -c "
import json, sys
d = json.load(sys.stdin)
print('  order status:   ', d.get('status'))
for pu in d.get('purchase_units', []):
    for c in pu.get('payments', {}).get('captures', []):
        print('  capture id:     ', c.get('id'))
        print('  capture status: ', c.get('status'))
        print('  amount:         ', c.get('amount', {}).get('value'),
                                    c.get('amount', {}).get('currency_code'))
        sd = c.get('status_details')
        if sd:
            # A bank-funded payment settles later: PENDING, reason ECHECK.
            # That is exactly why TASK-106 treats the webhook as authoritative
            # rather than trusting this response.
            print('  status_details: ', sd, ' <-- NOT settled yet')
"
echo
echo "Done. A COMPLETED order with a capture id is TASK-105's expected result,"
echo "end to end. The capture id is what belongs in"
echo "payment_transactions.provider_reference."
