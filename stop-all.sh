#!/usr/bin/env bash
# Stops the services. Containers stay up unless you pass --all, since they hold
# your data and starting them again is the slow part.
set -uo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")" || exit 1

PORTS=(8090 8091 8092 8093 8094 8095 8096 8097 8098)

# Confirms the port is actually free afterwards rather than trusting the kill's
# exit code. Two separate problems made that necessary: a kill that genuinely
# succeeds still leaves the socket held for as long as the JVM takes to die, and
# the old `taskkill` reported success while killing nothing at all.
#
# The previous version also printed nothing when the kill failed, because the
# message hung off `&&` with no else branch — a silent failure in a script whose
# whole job is to report what it stopped.
echo "== services =="
for port in "${PORTS[@]}"; do
  pid=$(netstat -ano | grep -E ":$port +[0-9.:]+ +LISTENING" | awk '{print $NF}' | head -1)
  if [ -z "$pid" ]; then
    echo "  port $port  already free"
    continue
  fi

  # Stop-Process, not taskkill — see the note above free_port in start-all.sh.
  # WMI is disabled here (HRESULT 0x80070422), taskkill depends on it, and it
  # reports failure through a misleading message while still exiting 0.
  powershell.exe -NoProfile -Command "Stop-Process -Id $pid -Force" >/dev/null 2>&1
  waited=0
  while [ "$waited" -lt 15 ]; do
    netstat -ano | grep -qE ":$port +[0-9.:]+ +LISTENING" || break
    sleep 1
    waited=$((waited + 1))
  done

  if netstat -ano | grep -qE ":$port +[0-9.:]+ +LISTENING"; then
    echo "  port $port  STILL HELD by pid $pid after 15s — kill it manually"
  else
    echo "  port $port  stopped (pid $pid)"
  fi
done

if [ "${1:-}" = "--all" ]; then
  echo "== containers =="
  (cd infra && docker compose down)
  echo "  containers stopped (named volumes kept — your data survives)"
else
  echo "== containers left running; use ./stop-all.sh --all to stop them too =="
fi
