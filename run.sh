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
  *)
    echo "Usage: ./run.sh <name>"
    echo
    echo "  gateway    api-gateway                8090"
    echo "  auth       customer-auth-service      8091"
    echo "  internal   internal-identity-service  8092"
    echo "  address    address-service            8093"
    echo "  catalog    catalog-service            8094"
    exit 1 ;;
esac

set -a; source infra/.env; set +a

# common lives in ~/.m2, not the source tree, so a change to it is invisible
# to the services until installed. Cheap enough to do every time.
./mvnw -q -pl services/common -am install -DskipTests || exit 1

PID=$(netstat -ano | grep -E ":$PORT +[0-9.:]+ +LISTENING" | awk '{print $NF}' | head -1)
if [ -n "$PID" ]; then
  echo "freeing port $PORT (pid $PID)"
  taskkill //PID "$PID" //F >/dev/null 2>&1
  sleep 1
fi

echo "starting $MODULE on $PORT"
exec ./mvnw -pl "$MODULE" spring-boot:run
