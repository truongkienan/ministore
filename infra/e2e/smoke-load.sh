#!/bin/sh
# E2E-06, performance smoke -- TASK-188.
#
#   docker exec e2e-driver sh /smoke-load.sh [requests]
#
# A MODEST SMOKE TEST, AND IT SAYS SO. This is sequential curl inside one
# container: it measures per-request latency under no concurrency, which is
# enough to find an obvious bottleneck and to answer "does the cache help", and
# is NOT a throughput benchmark. Calling it one would be the dishonest part.
#
# Run from inside the network, like every other script here: the host's port
# forwarding degrades before the engine does (v13.1), and a latency number taken
# through a degrading forwarder measures the forwarder.

set -u

BASE="${BASE:-http://api-gateway:8090}"
N="${1:-30}"

# Milliseconds, mean and max, over N sequential requests.
measure() {
    _label="$1"; _url="$2"
    _total=0; _max=0; _bad=0; _i=0
    while [ "$_i" -lt "$N" ]; do
        _out=$(curl -s -o /dev/null -w '%{http_code} %{time_total}' "$_url")
        _code=${_out%% *}
        _secs=${_out##* }
        _ms=$(printf '%s' "$_secs" | awk '{printf "%d", $1 * 1000}')
        [ "$_code" = "200" ] || _bad=$((_bad + 1))
        _total=$((_total + _ms))
        [ "$_ms" -gt "$_max" ] && _max=$_ms
        _i=$((_i + 1))
    done
    printf '  %-34s mean %4dms   max %4dms   non-200 %d\n' \
        "$_label" "$((_total / N))" "$_max" "$_bad"
}

printf 'E2E-06: %d sequential requests each, from inside the network\n\n' "$N"

printf 'Browsing and search\n'
measure "shop listing" "$BASE/api/v1/shop/products"
measure "search q=Kale" "$BASE/api/v1/shop/products?q=Kale"
measure "search q=nothingmatches" "$BASE/api/v1/shop/products?q=nothingmatches"

printf '\nThe cached path - address hierarchy\n'
# address-service caches the hierarchy in Redis (TASK-052). The FIRST call after
# an eviction populates it; the rest should be materially faster. If they are
# not, either the cache is not being hit or the query was never the cost.
measure "countries (warm)" "$BASE/api/v1/addresses/countries"
measure "provinces of VN (warm)" "$BASE/api/v1/addresses/countries/VN/provinces"

printf '\nStatic, through nginx\n'
measure "client index.html" "http://client-web:8080/"
measure "dashboard index.html" "http://dashboard-web:8080/"

printf '\nNote: sequential, single-client, no concurrency. Enough to spot an\n'
printf 'obvious bottleneck and to compare paths against each other; not a\n'
printf 'throughput figure, and not presented as one.\n'
