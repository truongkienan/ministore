#!/usr/bin/env bash
# Starts the whole local stack: containers, then all services, then waits for health.
# Safe to re-run — it frees the ports first, so a stale forked JVM cannot survive.
set -uo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")" || exit 1
ROOT=$(pwd)
LOGS="$ROOT/logs"
mkdir -p "$LOGS"

# name:port:module — add a line per service as later phases bring them online.
SERVICES=(
  "api-gateway:8090:services/api-gateway"
  "customer-auth:8091:services/customer-auth-service"
  "internal-identity:8092:services/internal-identity-service"
  "address:8093:services/address-service"
  "catalog:8094:services/catalog-service"
    "inventory:8095:services/inventory-service"
  "customer:8096:services/customer-service"
    "cart:8097:services/cart-service"
)

free_port() {
  local port=$1 pid
  pid=$(netstat -ano | grep -E ":$port +[0-9.:]+ +LISTENING" | awk '{print $NF}' | head -1)
  if [ -n "$pid" ]; then
    echo "  freeing port $port (pid $pid)"
    taskkill //PID "$pid" //F >/dev/null 2>&1
    sleep 1
  fi
}

wait_for_health() {
  local name=$1 port=$2 tries=60
  while [ "$tries" -gt 0 ]; do
    if [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 \
            "http://localhost:$port/actuator/health" 2>/dev/null)" = "200" ]; then
      echo "  $name    ready on $port"
      return 0
    fi
    sleep 2
    tries=$((tries - 1))
  done
  echo "  $name    FAILED — see logs/$name.log"
  return 1
}

echo "== environment =="
if [ ! -f infra/.env ]; then
  echo "  infra/.env is missing. Copy infra/.env.example and fill it in."
  exit 1
fi
set -a; source infra/.env; set +a
echo "  infra/.env loaded"

echo "== containers =="
(cd infra && docker compose up -d) || { echo "  docker compose failed — is Docker Desktop running?"; exit 1; }

echo "== waiting for postgres =="
for _ in $(seq 1 30); do
  if docker exec ministore-postgres pg_isready -q >/dev/null 2>&1; then
    echo "  postgres accepting connections"
    break
  fi
  sleep 2
done

# Installs common into ~/.m2 so the services resolve the current version.
# Skipping this is what made a common change appear to have no effect.
echo "== build =="
./mvnw -q -DskipTests install || { echo "  build failed"; exit 1; }
echo "  all modules installed"

echo "== services =="
for entry in "${SERVICES[@]}"; do
  IFS=: read -r name port module <<< "$entry"
  free_port "$port"
  nohup ./mvnw -pl "$module" spring-boot:run > "$LOGS/$name.log" 2>&1 &
  echo "  $name    starting"
done

echo "== health =="
failed=0
for entry in "${SERVICES[@]}"; do
  IFS=: read -r name port module <<< "$entry"
  wait_for_health "$name" "$port" || failed=1
done

if [ "$failed" -eq 0 ]; then
  echo
  echo "  gateway            http://localhost:8090"
  echo "  customer-auth      http://localhost:8091"
  echo "  internal-identity  http://localhost:8092"
  echo "  address            http://localhost:8093"
  echo "  catalog            http://localhost:8094"
  echo "  logs               logs/*.log"
    echo "  inventory          http://localhost:8095"
      echo "  customer           http://localhost:8096"
    echo "  cart               http://localhost:8097"
fi
exit "$failed"
