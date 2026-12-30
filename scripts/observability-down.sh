#!/usr/bin/env bash
# Toggles the observability layer off by deleting its namespace (collector,
# Prometheus, Grafana, Loki, Tempo, kafka-exporter and, if present, the
# alerts layer running in the same namespace).
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

if ! command -v kubectl >/dev/null 2>&1; then
  echo "observability-down: kubectl not found" >&2
  exit 1
fi

if ! kubectl delete namespace observability --ignore-not-found >/dev/null 2>&1; then
  echo "observability-down: failed to delete namespace observability" >&2
  exit 1
fi

echo "observability-down: observability layer removed (namespace observability deleted)"
