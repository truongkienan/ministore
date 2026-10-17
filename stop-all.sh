#!/usr/bin/env bash
# Stops the services. Containers stay up unless you pass --all, since they hold
# your data and starting them again is the slow part.
set -uo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")" || exit 1

PORTS=(8090 8091 8092 8093 8094 8095 8096 8097)

echo "== services =="
for port in "${PORTS[@]}"; do
  pid=$(netstat -ano | grep -E ":$port +[0-9.:]+ +LISTENING" | awk '{print $NF}' | head -1)
  if [ -n "$pid" ]; then
    taskkill //PID "$pid" //F >/dev/null 2>&1 && echo "  port $port  stopped (pid $pid)"
  else
    echo "  port $port  already free"
  fi
done

if [ "${1:-}" = "--all" ]; then
  echo "== containers =="
  (cd infra && docker compose down)
  echo "  containers stopped (named volumes kept — your data survives)"
else
  echo "== containers left running; use ./stop-all.sh --all to stop them too =="
fi
