#!/usr/bin/env bash
# Inspects the in-cluster circulation DLQ (message headers + decoded payload as
# JSON). Pass --replay to republish each DLQ message to its original topic
# (or --target-topic <topic>) for reprocessing.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

TOPIC="${FINES_DLQ_TOPIC:-circulation.events.dlq}"
COUNT="${DLQ_COUNT:-20}"
TIMEOUT_MS="${DLQ_TIMEOUT_MS:-5000}"

kubectl -n dev rollout status deployment/fines --timeout=30s >/dev/null
MSYS_NO_PATHCONV=1 kubectl -n dev exec deployment/fines -- \
  java -Dloader.main=com.microdemo.fines.tools.DlqInspector \
  -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher \
  --bootstrap redpanda.redpanda.svc.cluster.local:9092 \
  --schema-registry http://redpanda.redpanda.svc.cluster.local:8081 \
  --topic "$TOPIC" \
  --count "$COUNT" \
  --timeout-ms "$TIMEOUT_MS" \
  "$@"
