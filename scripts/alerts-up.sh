#!/usr/bin/env bash
# Deploys the alerting layer: Alertmanager (routing to Mailpit) and the
# Prometheus alert rules ConfigMap, then restarts Prometheus/Alertmanager so
# the rules and config are loaded. Requires scripts/observability-up.sh and the
# Mailpit sink from the platform.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

while [ $# -gt 0 ]; do
  case "$1" in
    -h|--help)
      echo "usage: alerts-up.sh"
      exit 0
      ;;
    *)
      echo "alerts-up: unknown argument '$1'" >&2
      exit 2
      ;;
  esac
done

if ! command -v kubectl >/dev/null 2>&1; then
  echo "alerts-up: kubectl not found; run make up first" >&2
  exit 1
fi

if ! kubectl get namespace observability >/dev/null 2>&1; then
  echo "alerts-up: namespace observability missing; run scripts/observability-up.sh first" >&2
  exit 1
fi
if ! kubectl -n observability get deployment prometheus >/dev/null 2>&1; then
  echo "alerts-up: Prometheus is not deployed; run scripts/observability-up.sh first" >&2
  exit 1
fi
if ! kubectl -n mailpit get deployment mailpit >/dev/null 2>&1; then
  echo "alerts-up: Mailpit sink is not deployed; run make up/deploy first" >&2
  exit 1
fi

echo "alerts-up: applying Alertmanager and Prometheus alert rules"
kubectl apply -k platform/observability/alerts >/dev/null

kubectl -n observability rollout restart deployment/alertmanager >/dev/null
kubectl -n observability rollout restart deployment/prometheus >/dev/null
kubectl -n observability rollout status deployment/alertmanager --timeout=120s >/dev/null
kubectl -n observability rollout status deployment/prometheus --timeout=180s >/dev/null

echo "alerts-up: Alertmanager ready; notifications route to Mailpit at http://localhost:8000/mailpit (alerts@library.test)"
echo "alerts-up: Alertmanager UI: kubectl -n observability port-forward svc/alertmanager 9093:9093 -> http://localhost:9093"
echo "alerts-up: rules loaded from ConfigMap prometheus-alert-rules; run scripts/alerts-scenario.sh status to inspect"
