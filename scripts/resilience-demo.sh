#!/usr/bin/env bash
# End-to-end resilience demo: applies the mesh resilience policies, proves the
# Fines fault-injection scenarios (abort 500 + 2s delay) and proves pod-kill
# traffic rerouting on Catalog.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

require() {
  command -v "$1" >/dev/null 2>&1 || { echo "resilience-demo: $1 not found on PATH" >&2; exit 1; }
}
require kubectl

echo "resilience-demo: applying Fines/Catalog destination policies"
kubectl apply -f "$ROOT/platform/resilience/fines-resilience.yaml" >/dev/null
kubectl apply -f "$ROOT/platform/resilience/catalog-resilience.yaml" >/dev/null

bash "$ROOT/scripts/resilience-fault-injection.sh" all
bash "$ROOT/scripts/resilience-pod-kill.sh" catalog

echo "resilience-demo: fault injection, graceful degradation/compensation, recovery and pod-kill rerouting all passed"
