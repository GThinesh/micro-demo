#!/usr/bin/env bash
# Consumes circulation.events from the in-cluster Redpanda, decodes the Avro
# values through the schema registry and prints the events as JSON. Run after a
# borrow or return to observe the emitted event. The CLI runs inside the
# Circulation pod using the application jar's embedded dependencies.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

EVENT_COUNT="${EVENT_COUNT:-10}"
EVENT_TIMEOUT_MS="${EVENT_TIMEOUT_MS:-8000}"
TOPIC="${CIRCULATION_EVENTS_TOPIC:-circulation.events}"

kubectl -n dev rollout status deployment/circulation --timeout=30s >/dev/null
MSYS_NO_PATHCONV=1 kubectl -n dev exec deployment/circulation -- \
  java -Dloader.main=com.microdemo.circulation.tools.CirculationEventVerifier \
  -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher \
  --bootstrap redpanda.redpanda.svc.cluster.local:9092 \
  --schema-registry http://redpanda.redpanda.svc.cluster.local:8081 \
  --topic "$TOPIC" \
  --count "$EVENT_COUNT" \
  --timeout-ms "$EVENT_TIMEOUT_MS" 2>/dev/null | grep '^{'
