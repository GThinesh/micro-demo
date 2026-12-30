#!/usr/bin/env bash
# Deploys the memory-capped observability layer (OTel Collector, Prometheus,
# Grafana, Loki, Tempo, kafka-exporter) as a toggleable Kustomize profile.
# Usage: observability-up.sh [--profile full|lean]
# Env: OBSERVABILITY_PROFILE (full default), GRAFANA_ADMIN_PASSWORD (optional).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

PROFILE="${OBSERVABILITY_PROFILE:-full}"

while [ $# -gt 0 ]; do
  case "$1" in
    --profile)
      [ $# -ge 2 ] || { echo "observability-up: --profile requires full or lean" >&2; exit 2; }
      PROFILE="$2"
      shift 2
      ;;
    --profile=*)
      PROFILE="${1#--profile=}"
      shift
      ;;
    -h|--help)
      echo "usage: observability-up.sh [--profile full|lean]"
      exit 0
      ;;
    *)
      echo "observability-up: unknown argument '$1'" >&2
      exit 2
      ;;
  esac
done

case "$PROFILE" in
  full|lean) ;;
  *)
    echo "observability-up: unknown profile '$PROFILE' (expected full or lean)" >&2
    exit 2
    ;;
esac

if ! command -v kubectl >/dev/null 2>&1; then
  echo "observability-up: kubectl not found; run make up first" >&2
  exit 1
fi

kubectl create namespace observability --dry-run=client -o yaml | kubectl apply -f - >/dev/null

if ! kubectl -n observability get secret grafana-admin >/dev/null 2>&1; then
  if [ -n "${GRAFANA_ADMIN_PASSWORD:-}" ]; then
    admin_password="$GRAFANA_ADMIN_PASSWORD"
  elif command -v openssl >/dev/null 2>&1; then
    admin_password="$(openssl rand -hex 16)"
  else
    echo "observability-up: cannot generate Grafana admin password (openssl missing); set GRAFANA_ADMIN_PASSWORD" >&2
    exit 1
  fi
  kubectl -n observability create secret generic grafana-admin \
    --from-literal=admin-password="$admin_password" >/dev/null
  echo "observability-up: created generated dev secret 'grafana-admin' (user admin)"
fi

echo "observability-up: applying profile '${PROFILE}'"
kubectl apply -k "platform/observability/profiles/${PROFILE}" >/dev/null

for deployment in otel-collector prometheus grafana kafka-exporter; do
  kubectl -n observability rollout status "deployment/${deployment}" --timeout=240s >/dev/null
done
if [ "$PROFILE" = "full" ]; then
  for deployment in loki tempo; do
    kubectl -n observability rollout status "deployment/${deployment}" --timeout=240s >/dev/null
  done
fi

echo "observability-up: ${PROFILE} profile ready in namespace observability"
echo "observability-up: Grafana    kubectl -n observability port-forward svc/grafana 3000:3000 -> http://localhost:3000 (admin / secret grafana-admin)"
echo "observability-up: Prometheus kubectl -n observability port-forward svc/prometheus 9090:9090 -> http://localhost:9090"
if [ "$PROFILE" = "full" ]; then
  echo "observability-up: Loki/Tempo enabled (logs/traces); use scripts/observability-down.sh to toggle off"
else
  echo "observability-up: lean profile active (metrics only; Loki/Tempo omitted)"
fi
