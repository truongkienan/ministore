#!/bin/sh
# A full demo catalogue, modelled on the twelve products in the vegefoods
# template (template/client/vegefoods_template/shop.html). Creates three
# categories and twelve published products, each with one default USD variant,
# a category, stock, and the template's own product photo.
#
# WHY USD, NOT THE TEMPLATE'S $120: the template prices are placeholders
# ($120 for a cabbage). This uses believable grocery prices so a demo reads as
# a real shop, and USD so the PayPal checkout path works - VND cannot settle
# (v11.74). The three products the template drew on sale (Bell Pepper, Tomato,
# Onion) keep a compareAtPrice, so the storefront shows a struck-through price.
#
# WHY A SCRIPT AND NOT A SQL SEED: stock lives in inventory-service and its row
# is created by a Kafka consumer from catalog's product event, never by the
# catalog INSERT - so a SQL seed into catalog alone yields products that cannot
# be added to a cart. Driving the admin API creates the cross-service state the
# real system does, and waits for the inventory row before receiving stock,
# exactly as purchase-flow.sh does.
#
# RE-RUNNABLE: slugs are stable, so a product that already exists answers 409
# and is skipped. Stock is received ONLY on a fresh 201, so re-running never
# double-counts it.
#
# It runs INSIDE a container on the `ministore` network (host port forwarding
# degrades before the engine does, v13.1), with the template images copied in:
#
#   docker run -d --name demo-seeder --network ministore \
#       --entrypoint sleep curlimages/curl:latest infinity
#   docker cp infra/e2e/demo-catalogue.sh demo-seeder:/demo-catalogue.sh
#   docker cp frontend/client/src/assets/images demo-seeder:/images
#   docker exec -e ADMIN_USER -e ADMIN_PASS demo-seeder sh /demo-catalogue.sh
#
# Credentials come from the environment and are never written here (rule 6):
# pass the bootstrap administrator with `docker exec -e`.

set -u

BASE="${BASE:-http://api-gateway:8090}"
ADMIN_USER="${ADMIN_USER:?set ADMIN_USER from BOOTSTRAP_ADMIN_USERNAME}"
ADMIN_PASS="${ADMIN_PASS:?set ADMIN_PASS from BOOTSTRAP_ADMIN_PASSWORD}"
NEW_ADMIN_PASS="${NEW_ADMIN_PASS:-${ADMIN_PASS}-e2e}"
IMAGES="${IMAGES:-/images}"

AUTH=""
RESP_BODY=""
RESP_CODE=""
STEP=0

say() { STEP=$((STEP + 1)); printf '\n%2d. %s\n' "$STEP" "$1"; }
ok()  { printf '      ok: %s\n' "$1"; }
warn(){ printf '      -- %s\n' "$1"; }
die() { printf '\n   FAILED: %s\n   code=%s body=%s\n' "$1" "$RESP_CODE" "$RESP_BODY"; exit 1; }

# JSON body call. AUTH is attached when set.
call() {
    _m="$1"; _p="$2"; _b="${3:-}"
    set -- -s -X "$_m" -o /tmp/body -w '%{http_code}' -H 'Content-Type: application/json'
    [ -n "$AUTH" ] && set -- "$@" -H "Authorization: Bearer $AUTH"
    [ -n "$_b" ] && set -- "$@" --data "$_b"
    RESP_CODE=$(curl "$@" "$BASE$_p")
    RESP_BODY=$(cat /tmp/body 2>/dev/null)
}

# multipart upload of one file part named "file".
upload() {
    _p="$1"; _file="$2"
    RESP_CODE=$(curl -s -X POST -o /tmp/body -w '%{http_code}' \
        -H "Authorization: Bearer $AUTH" \
        -F "file=@${_file};type=image/jpeg" "$BASE$_p")
    RESP_BODY=$(cat /tmp/body 2>/dev/null)
}

field() { printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | cut -d'"' -f4; }
number(){ printf '%s' "$1" | tr '{},' '\n\n\n' | grep -m1 "\"$2\"[[:space:]]*:" | sed 's/[^0-9a-zA-Z.]//g; s/.*://'; }

printf 'Demo catalogue against %s\n' "$BASE"

# ----------------------------------------------------------------- staff login
say 'Internal login (bootstrap administrator)'
call POST /api/v1/auth/internal/login "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}"
if [ "$RESP_CODE" != "200" ]; then
    warn 'bootstrap password refused; trying the post-change one'
    call POST /api/v1/auth/internal/login "{\"username\":\"$ADMIN_USER\",\"password\":\"$NEW_ADMIN_PASS\"}"
    [ "$RESP_CODE" = "200" ] || die 'neither password works'
    ADMIN_PASS="$NEW_ADMIN_PASS"
fi
AUTH=$(field "$RESP_BODY" accessToken)
[ -n "$AUTH" ] || die 'no accessToken'
if [ "$(number "$RESP_BODY" mustChangePassword)" = "true" ]; then
    say 'Forced password change (first login for every internal user)'
    call POST /api/v1/auth/internal/password "{\"newPassword\":\"$NEW_ADMIN_PASS\"}"
    [ "$RESP_CODE" = "204" ] || die 'password change failed'
    call POST /api/v1/auth/internal/login "{\"username\":\"$ADMIN_USER\",\"password\":\"$NEW_ADMIN_PASS\"}"
    AUTH=$(field "$RESP_BODY" accessToken)
    [ -n "$AUTH" ] || die 'no token after change'
fi
ok 'token acquired'

say 'Read a seeded unit code'
call GET /api/v1/admin/units
UNIT=$(field "$RESP_BODY" code)
[ -n "$UNIT" ] || die 'no unit codes'
ok "unit=$UNIT"

# -------------------------------------------------------------- categories
# A category is created once; a second run finds it by slug from the list.
ensure_category() {
    _name="$1"; _slug="$2"; _desc="$3"
    call POST /api/v1/admin/categories \
        "{\"name\":\"$_name\",\"slug\":\"$_slug\",\"description\":\"$_desc\",\"displayOrder\":0,\"active\":true}"
    case "$RESP_CODE" in
        200|201) field "$RESP_BODY" id ;;
        409) call GET "/api/v1/admin/categories"
             printf '%s' "$RESP_BODY" | tr '{}' '\n\n' | grep "\"slug\":\"$_slug\"" | grep -m1 -oE '"id":"[0-9a-f-]+"' | cut -d'"' -f4 ;;
        *)  printf '' ;;
    esac
}

say 'Create the three categories'
CAT_VEG=$(ensure_category "Vegetables" "vegetables" "Fresh vegetables")
CAT_FRUIT=$(ensure_category "Fruits" "fruits" "Fresh fruit")
CAT_JUICE=$(ensure_category "Juices" "juices" "Cold-pressed juices")
[ -n "$CAT_VEG" ] && [ -n "$CAT_FRUIT" ] && [ -n "$CAT_JUICE" ] || die "a category id is empty (veg=$CAT_VEG fruit=$CAT_FRUIT juice=$CAT_JUICE)"
ok "vegetables=$CAT_VEG fruits=$CAT_FRUIT juices=$CAT_JUICE"

# ----------------------------------------------------------------- products
# Fields, pipe-separated: slug | name | unit | price | compareAt | catvar | image | description
# compareAt is '-' when the item is not on sale; catvar is VEG|FRUIT|JUICE.
PRODUCTS="
bell-pepper|Bell Pepper|kg|4.50|6.00|VEG|product-1.jpg|Crisp red and yellow bell peppers, sweet and ready to roast.
strawberry|Strawberry|kg|6.00|-|FRUIT|product-2.jpg|Fragrant strawberries picked at peak ripeness.
green-beans|Green Beans|kg|3.20|-|VEG|product-3.jpg|Tender green beans, snapped fresh.
purple-cabbage|Purple Cabbage|piece|2.80|-|VEG|product-4.jpg|A dense head of purple cabbage, great raw or braised.
tomato|Tomato|kg|3.50|4.80|VEG|product-5.jpg|Vine-ripened tomatoes with a deep summer flavour.
broccoli|Broccoli|piece|2.60|-|VEG|product-6.jpg|Firm green broccoli crowns.
carrots|Carrots|kg|2.20|-|VEG|product-7.jpg|Sweet whole carrots, tops trimmed.
fruit-juice|Fruit Juice|piece|4.00|-|JUICE|product-8.jpg|Cold-pressed mixed fruit juice, no added sugar.
onion|Onion|kg|1.90|2.50|VEG|product-9.jpg|Yellow cooking onions.
apple|Apple|kg|3.80|-|FRUIT|product-10.jpg|Crisp eating apples, a balanced sweet-tart bite.
garlic|Garlic|piece|1.20|-|VEG|product-11.jpg|Plump garlic bulbs with papery skins.
chilli|Chilli|g|0.90|-|VEG|product-12.jpg|Hot red chillies for heat and colour.
"

CREATED=0
SKIPPED=0
printf '%s\n' "$PRODUCTS" | while IFS='|' read -r slug name unit price compare catvar image desc; do
    [ -n "$slug" ] || continue
    case "$catvar" in
        VEG)   CAT="$CAT_VEG" ;;
        FRUIT) CAT="$CAT_FRUIT" ;;
        JUICE) CAT="$CAT_JUICE" ;;
        *)     CAT="$CAT_VEG" ;;
    esac

    say "Product: $name"

    if [ "$compare" = "-" ]; then
        VARIANT="{\"sku\":\"DEMO-$slug\",\"name\":\"$name\",\"price\":\"$price\",\"currency\":\"USD\",\"isDefault\":true}"
    else
        VARIANT="{\"sku\":\"DEMO-$slug\",\"name\":\"$name\",\"price\":\"$price\",\"compareAtPrice\":\"$compare\",\"currency\":\"USD\",\"isDefault\":true}"
    fi
    call POST /api/v1/admin/products \
        "{\"name\":\"$name\",\"slug\":\"$slug\",\"description\":\"$desc\",\"unitCode\":\"$unit\",\"variants\":[$VARIANT]}"

    if [ "$RESP_CODE" = "409" ]; then
        warn 'already exists; skipping (stock not re-received)'
        continue
    fi
    [ "$RESP_CODE" = "201" ] || die "create failed"
    PID=$(field "$RESP_BODY" id)
    VID=$(printf '%s' "$RESP_BODY" | tr '{},' '\n\n\n' | grep -m2 '"id"' | tail -1 | cut -d'"' -f4)
    [ -n "$PID" ] && [ -n "$VID" ] || die "no product/variant id"
    ok "product=$PID"

    call PUT "/api/v1/admin/products/$PID/categories" "{\"categoryIds\":[\"$CAT\"]}"
    case "$RESP_CODE" in 200|204) ok 'category set' ;; *) warn "category not set (code=$RESP_CODE)" ;; esac

    call POST "/api/v1/admin/products/$PID/publish"
    case "$RESP_CODE" in 200|204) ok 'published' ;; *) die 'publish failed' ;; esac

    if [ -f "$IMAGES/$image" ]; then
        upload "/api/v1/admin/products/$PID/images" "$IMAGES/$image"
        case "$RESP_CODE" in 200|201) ok "image $image uploaded (primary)" ;; *) warn "image upload code=$RESP_CODE" ;; esac
    else
        warn "image $image not found under $IMAGES; skipping photo"
    fi

    # Inventory row arrives by Kafka, not with the variant (v11.22). Wait for it.
    i=0
    while [ $i -lt 30 ]; do
        call GET "/api/v1/admin/stock/$VID"
        case "$RESP_CODE:$RESP_BODY" in *quantityOnHand*) break ;; esac
        i=$((i + 1)); sleep 1
    done
    case "$RESP_BODY" in
        *quantityOnHand*)
            call POST /api/v1/admin/stock/adjust \
                "{\"variantId\":\"$VID\",\"type\":\"RECEIPT\",\"quantity\":150,\"reason\":\"demo catalogue\"}"
            case "$RESP_CODE" in 200|201|204) ok '150 units received' ;; *) warn "stock adjust code=$RESP_CODE" ;; esac ;;
        *) warn 'no inventory row after 30s; product published without stock' ;;
    esac
done

say 'Done. Listing the published storefront catalogue'
AUTH=""
call GET "/api/v1/shop/products?size=50"
COUNT=$(number "$RESP_BODY" totalElements)
printf '      storefront now lists totalElements=%s\n' "${COUNT:-?}"
printf '\nDemo catalogue seeded.\n'
