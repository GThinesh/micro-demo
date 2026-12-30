#!/usr/bin/env bash
# Consumes members.events from the in-cluster Redpanda, decodes the Avro values
# through the schema registry and prints the events as JSON. Run after a
# member change (e.g. registering or suspending a member) to observe the emitted event. The CLI
# runs inside the Members pod (which already reaches Redpanda over the cluster
# network) using the application jar's embedded dependencies.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

EVENT_COUNT="${EVENT_COUNT:-10}"
EVENT_TIMEOUT_MS="${EVENT_TIMEOUT_MS:-8000}"
TOPIC="${MEMBERS_EVENTS_TOPIC:-members.events}"

kubectl -n dev rollout status deployment/members --timeout=30s >/dev/null
MSYS_NO_PATHCONV=1 kubectl -n dev exec deployment/members -- \
  java -Dloader.main=com.microdemo.members.tools.MembersEventVerifier \
  -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher \
  --bootstrap redpanda.redpanda.svc.cluster.local:9092 \
  --schema-registry http://redpanda.redpanda.svc.cluster.local:8081 \
  --topic "$TOPIC" \
  --count "$EVENT_COUNT" \
  --timeout-ms "$EVENT_TIMEOUT_MS" 2>/dev/null | grep '^{'
