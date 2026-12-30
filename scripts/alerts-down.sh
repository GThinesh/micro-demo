#!/usr/bin/env bash
# Removes the alerting layer (Alertmanager + Prometheus rules) and restarts
# Prometheus so the deleted rules are unloaded. Leaves the observability stack
# in place; use scripts/observability-down.sh to remove everything.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

if ! command -v kubectl >/dev/null 2>&1; then
  echo "alerts-down: kubectl not found" >&2
  exit 1
fi

if ! kubectl delete -k platform/observability/alerts --ignore-not-found >/dev/null 2>&1; then
  echo "alerts-down: failed to delete alerts kustomization" >&2
  exit 1
fi

if kubectl -n observability get deployment prometheus >/dev/null 2>&1; then
  kubectl -n observability rollout restart deployment/prometheus >/dev/null 2>&1 || true
  kubectl -n observability rollout status deployment/prometheus --timeout=120s >/dev/null 2>&1 || true
fi

echo "alerts-down: alerting layer removed (Alertmanager and Prometheus rules deleted)"
