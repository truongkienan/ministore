#!/usr/bin/env bash
# Run one service. Usage: ./run.sh <name>
set -uo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")" || exit 1

case "${1:-}" in
  gateway|api-gateway)         MODULE=services/api-gateway;               PORT=8090 ;;
  auth|customer-auth)          MODULE=services/customer-auth-service;     PORT=8091 ;;
  internal|internal-identity)  MODULE=services/internal-identity-service; PORT=8092 ;;
  address)                     MODULE=services/address-service;           PORT=8093 ;;
  catalog)                     MODULE=services/catalog-service;           PORT=8094 ;;
  inventory)                   MODULE=services/inventory-service;         PORT=8095 ;;
  customer)                    MODULE=services/customer-service;          PORT=8096 ;;
  cart)                        MODULE=services/cart-service;              PORT=8097 ;;
  order)                       MODULE=services/order-service;             PORT=8098 ;;
  *)
    echo "Usage: ./run.sh <name>"
    echo
    echo "  gateway    api-gateway                8090"
    echo "  auth       customer-auth-service      8091"
    echo "  internal   internal-identity-service  8092"
    echo "  address    address-service            8093"
    echo "  catalog    catalog-service            8094"
    echo "  inventory  inventory-service          8095"
    echo "  customer   customer-service           8096"
    echo "  cart       cart-service               8097"
    echo "  order      order-service              8098"
    exit 1 ;;
esac

set -a; source infra/.env; set +a

# common lives in ~/.m2, not the source tree, so a change to it is invisible
# to the services until installed. Cheap enough to do every time.
./mvnw -q -pl services/common -am install -DskipTests || exit 1

PID=$(netstat -ano | grep -E ":$PORT +[0-9.:]+ +LISTENING" | awk '{print $NF}' | head -1)
if [ -n "$PID" ]; then
  echo "freeing port $PORT (pid $PID)"
  # Stop-Process, not taskkill. WMI is disabled on this machine
  # (HRESULT 0x80070422, ERROR_SERVICE_DISABLED) and taskkill depends on it, so
  # it fails with "The service cannot be started..." AND exits 0 — a kill that
  # reports success while killing nothing.
  powershell.exe -NoProfile -Command "Stop-Process -Id $PID -Force" >/dev/null 2>&1

  # Wait for the socket to be released rather than assuming one second is
  # enough. A JVM takes a moment to die, and spring-boot:run below would fail
  # to bind while the old process kept serving.
  waited=0
  while [ "$waited" -lt 15 ]; do
    netstat -ano | grep -qE ":$PORT +[0-9.:]+ +LISTENING" || break
    sleep 1
    waited=$((waited + 1))
  done

  if netstat -ano | grep -qE ":$PORT +[0-9.:]+ +LISTENING"; then
    echo "port $PORT is still held by pid $PID after 15s — kill it manually"
    exit 1
  fi
fi

echo "starting $MODULE on $PORT"
exec ./mvnw -pl "$MODULE" spring-boot:run
