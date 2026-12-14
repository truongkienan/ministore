#!/bin/sh
# E2E-05, dashboard administrative flows -- TASK-186.
#
#   docker exec -e ADMIN_USER -e ADMIN_PASS e2e-driver sh /dashboard-admin.sh
#
# WHAT THIS IS FOR, beyond "the endpoints answer". The task asks for permission
# ENFORCEMENT verified throughout, which means the interesting assertions are the
# REFUSALS - and a refusal is only evidence if the same call succeeds for someone
# who is allowed. So this creates a role with exactly ONE permission, gives it to
# a new user, and then checks that user can do the one thing and is refused the
# next.
#
# It drives the APIs the dashboard drives, not the Angular app: the app is a
# client of these, and a browser cannot assert a 403 from a service.

set -u

BASE="${BASE:-http://api-gateway:8090}"
ADMIN_USER="${ADMIN_USER:?set ADMIN_USER}"
ADMIN_PASS="${ADMIN_PASS:?set ADMIN_PASS}"

STAMP=$(date +%s)
LIMITED_ROLE="E2E_READER_$STAMP"
LIMITED_USER="e2e-reader-$STAMP"
LIMITED_PASS="e2e-reader-pass-$STAMP"
NEW_LIMITED_PASS="${LIMITED_PASS}-changed"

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
    set -- -s -X "$_m" -o /tmp/adm -w '%{http_code}' -H 'Content-Type: application/json'
    [ -n "$AUTH" ] && set -- "$@" -H "Authorization: Bearer $AUTH"
    [ -n "$_b" ] && set -- "$@" --data "$_b"
    RESP_CODE=$(curl "$@" "$BASE$_p")
    RESP_BODY=$(cat /tmp/adm 2>/dev/null)
}

field() { printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | cut -d'"' -f4; }

# The id of a named permission, from the registry rather than a hardcoded UUID.
permission_id() {
    printf '%s' "$RESP_BODY" | tr '{}' '\n\n' \
        | grep "\"code\"[[:space:]]*:[[:space:]]*\"$1\"" | head -1 \
        | tr ',' '\n' | grep -m1 '"id"' | cut -d'"' -f4
}

printf 'E2E-05 against %s\n' "$BASE"

say 'Internal login as the administrator'
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}"
[ "$RESP_CODE" = "200" ] || die 'admin login failed'
AUTH=$(field "$RESP_BODY" accessToken)
[ -n "$AUTH" ] || die 'no accessToken'
RESP_BODY=""
ok 'signed in'

say 'Read the permission registry'
call GET /api/v1/internal/permissions
[ "$RESP_CODE" = "200" ] || die 'could not read permissions'
PRODUCT_READ=$(permission_id "product:read")
[ -n "$PRODUCT_READ" ] || die 'product:read not found in the registry'
ok "product:read = $PRODUCT_READ"

# A NEW role, never a seeded one: setPermissions refuses is_system roles
# outright, and ADMIN, CATALOG_MANAGER and ORDER_MANAGER are all system roles -
# "stripping role:update from ADMIN would leave nobody able to put it back"
# (v11.20). A role created here is non-system and therefore editable.
say 'Create a role with exactly one permission'
call POST /api/v1/internal/roles \
    "{\"name\":\"$LIMITED_ROLE\",\"description\":\"E2E-05 read-only probe\"}"
case "$RESP_CODE" in 200|201) ;; *) die 'role creation refused' ;; esac
ROLE_ID=$(field "$RESP_BODY" id)
[ -n "$ROLE_ID" ] || die 'no role id'
call PUT "/api/v1/internal/roles/$ROLE_ID/permissions" "{\"permissionIds\":[\"$PRODUCT_READ\"]}"
case "$RESP_CODE" in 200|204) ;; *) die 'granting product:read refused' ;; esac
ok "$LIMITED_ROLE holds product:read only"

say 'Create an internal user and give it that role'
call POST /api/v1/internal/users "$(cat <<JSON
{"username":"$LIMITED_USER","email":"$LIMITED_USER@example.test",
 "fullName":"E2E Reader","password":"$LIMITED_PASS"}
JSON
)"
case "$RESP_CODE" in 200|201) ;; *) die 'user creation refused' ;; esac
USER_ID=$(field "$RESP_BODY" id)
[ -n "$USER_ID" ] || die 'no user id'
call PUT "/api/v1/internal/users/$USER_ID/roles" "{\"roleIds\":[\"$ROLE_ID\"]}"
case "$RESP_CODE" in 200|204) ;; *) die 'role assignment refused' ;; esac
ok "$LIMITED_USER created with $LIMITED_ROLE"

# EVERY internal user's first login forces a change: InternalUser's
# administrator constructor sets must_change_password unconditionally, and the
# scoped token it issues carries no roles or perms at all (v11.19).
say 'The new user signs in and is forced to change its password'
ADMIN_TOKEN="$AUTH"
AUTH=""
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$LIMITED_USER\",\"password\":\"$LIMITED_PASS\"}"
[ "$RESP_CODE" = "200" ] || die 'the new user could not sign in'
AUTH=$(field "$RESP_BODY" accessToken)
MUST=$(printf '%s' "$RESP_BODY" | tr '{},' '\n\n\n' | grep -m1 mustChangePassword | sed 's/.*: *//')
[ "$MUST" = "true" ] || die "expected mustChangePassword=true, got $MUST"
ok 'forced change demanded, as it is for every first login'

say 'The scoped token is authenticated but carries no authority'
call GET /api/v1/internal/users
[ "$RESP_CODE" = "403" ] || die "expected 403 from a scoped token, got $RESP_CODE"
ok '403, not 401 - authenticated, without authority'

say 'Change the password and sign in again'
call POST /api/v1/auth/internal/password "{\"newPassword\":\"$NEW_LIMITED_PASS\"}"
[ "$RESP_CODE" = "204" ] || die 'password change refused'
AUTH=""
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$LIMITED_USER\",\"password\":\"$NEW_LIMITED_PASS\"}"
[ "$RESP_CODE" = "200" ] || die 'could not sign in with the new password'
AUTH=$(field "$RESP_BODY" accessToken)
RESP_BODY=""
ok 'full token acquired'

# THE PAIR THAT MAKES EITHER HALF EVIDENCE. One permission granted, so one call
# must succeed and the neighbouring one must not.
say 'With product:read only: the read succeeds'
call GET /api/v1/admin/products
[ "$RESP_CODE" = "200" ] || die "product:read should allow this, got $RESP_CODE"
ok '200'

# VALIDATION RUNS BEFORE AUTHORIZATION on the internal APIs, which v11.19
# records and which this asserts in both directions rather than tripping over.
# An unauthorised caller posting an INVALID body gets 400, so the request schema
# is learnable without permission; it takes a VALID body to see the 403. Not a
# bypass - the valid body is refused and writes nothing, which the read below
# confirms.
say 'With product:read only: an invalid body is a 400, before authorization'
call POST /api/v1/admin/products     "{\"name\":\"Should not exist\",\"slug\":\"nope-$STAMP\",\"unitCode\":\"kg\",\"variants\":[]}"
[ "$RESP_CODE" = "400" ] || die "expected 400 for an invalid body, got $RESP_CODE"
ok '400 - validation first, so the schema is learnable without permission'

say 'With product:read only: a VALID body is refused with 403'
call POST /api/v1/admin/products "$(cat <<JSON
{"name":"Should not exist $STAMP","slug":"nope-$STAMP","unitCode":"kg",
 "variants":[{"sku":"NOPE-$STAMP","name":"one","price":"1.00",
              "currency":"USD","isDefault":true}]}
JSON
)"
[ "$RESP_CODE" = "403" ] || die "expected 403 without product:create, got $RESP_CODE"
ok '403 - the refusal is the point, and the read above is what makes it evidence'

say 'And nothing was written: the slug is absent from the catalogue'
call GET "/api/v1/admin/products?q=nope-$STAMP"
[ "$RESP_CODE" = "200" ] || die 'could not re-read the catalogue'
printf '%s' "$RESP_BODY" | grep -q "nope-$STAMP" && die 'the refused product was created anyway'
ok 'absent - the 403 refused the write, it did not merely hide it'

say 'Stock adjustment is refused too (no inventory:update)'
call POST /api/v1/admin/stock/adjust \
    "{\"variantId\":\"00000000-0000-0000-0000-000000000000\",\"type\":\"RECEIPT\",\"quantity\":1,\"reason\":\"E2E-05\"}"
[ "$RESP_CODE" = "403" ] || die "expected 403 without inventory:update, got $RESP_CODE"
ok '403'

say 'Order processing is refused too (no order:update)'
call PATCH "/api/v1/internal/orders/00000000-0000-0000-0000-000000000000/status" \
    "{\"status\":\"CONFIRMED\",\"reason\":\"E2E-05\",\"internalNote\":\"must be refused\"}"
[ "$RESP_CODE" = "403" ] || die "expected 403 without order:update, got $RESP_CODE"
ok '403'

# `displayOrder` AND `active` ARE SENT EXPLICITLY, AND OMITTING THEM IS NOT A
# FIELD ERROR. CreateCategoryRequest declares displayOrder as a PRIMITIVE int,
# so a body without it cannot be deserialised at all: the answer is
# 400 MALFORMED_REQUEST, "The request could not be processed as sent", which
# names no field. Measured both ways - minimal body 400, full body 201 - and it
# is worth knowing because a client reading that message learns nothing about
# which field is missing.
say 'The administrator can do what the limited user cannot'
AUTH="$ADMIN_TOKEN"
call POST /api/v1/admin/categories "$(cat <<JSON
{"name":"E2E Category $STAMP","slug":"e2e-cat-$STAMP","description":"E2E-05",
 "parentId":null,"displayOrder":0,"active":true}
JSON
)"
case "$RESP_CODE" in 200|201) ok "category created" ;; *) die 'admin category creation refused' ;; esac

say 'Disable the probe user, which is the reversible half of user management'
call PUT "/api/v1/internal/users/$USER_ID/status" '{"status":"DISABLED"}'
case "$RESP_CODE" in 200|204) ok 'disabled' ;; *) die 'status change refused' ;; esac

say 'A disabled user cannot sign in'
AUTH=""
call POST /api/v1/auth/internal/login \
    "{\"username\":\"$LIMITED_USER\",\"password\":\"$NEW_LIMITED_PASS\"}"
[ "$RESP_CODE" = "401" ] || die "a disabled user should be refused, got $RESP_CODE"
ok '401 - and indistinguishable from a wrong password, which is deliberate'

printf '\n--- E2E-05 complete. ---\n'
printf 'role    : %s (%s)\n' "$LIMITED_ROLE" "$ROLE_ID"
printf 'user    : %s (%s)\n' "$LIMITED_USER" "$USER_ID"
printf '\nAudit records are verified separately - see TASK-186 in task_list.md.\n'
