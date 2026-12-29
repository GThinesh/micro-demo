#!/usr/bin/env bash
# Registers the committed catalog event schema and proves the schema registry
# enforces BACKWARD compatibility: an incompatible change is rejected.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

SCHEMA_FILE="$ROOT/contracts/avro/catalog-event.avsc"
SUBJECT="${EVENT_SCHEMA_SUBJECT:-catalog.events-value}"
REGISTRY_PORT="${SCHEMA_REGISTRY_PORT:-18081}"

PF_LOG="$(mktemp)"
kubectl -n redpanda port-forward svc/redpanda "${REGISTRY_PORT}:8081" >"$PF_LOG" 2>&1 &
PF_PID=$!
cleanup() {
  kill "$PF_PID" 2>/dev/null || true
  wait "$PF_PID" 2>/dev/null || true
  rm -f "$PF_LOG"
}
trap cleanup EXIT

BASE="http://127.0.0.1:${REGISTRY_PORT}"
for _ in $(seq 1 30); do
  if curl -fsS "$BASE/subjects" >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
curl -fsS "$BASE/subjects" >/dev/null

python3 - "$SCHEMA_FILE" "$BASE" "$SUBJECT" <<'PY'
import json
import sys
import urllib.error
import urllib.request

schema_path, base, subject = sys.argv[1], sys.argv[2], sys.argv[3]
with open(schema_path, encoding="utf-8") as handle:
    schema_json = handle.read()
schema = json.loads(schema_json)


def request(method, path, payload=None):
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Accept", "application/json")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=10) as response:
            body = response.read().decode("utf-8")
            return response.status, body
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode("utf-8")


status, body = request("PUT", f"/config/{subject}", {"compatibility": "BACKWARD"})
if status // 100 != 2:
    raise SystemExit(f"FAIL: could not set BACKWARD compatibility ({status}): {body}")
print(f"PASS: subject {subject} compatibility set to BACKWARD")

status, body = request("POST", f"/subjects/{subject}/versions?normalize=false",
                       {"schema": schema_json, "schemaType": "AVRO"})
if status // 100 != 2:
    raise SystemExit(f"FAIL: committed schema could not be registered ({status}): {body}")
print(f"PASS: committed schema registered ({body.strip()})")

status, body = request("POST", f"/compatibility/subjects/{subject}/versions/latest",
                       {"schema": schema_json, "schemaType": "AVRO"})
if status // 100 != 2 or json.loads(body).get("is_compatible") is not True:
    raise SystemExit(f"FAIL: committed schema should be compatible ({status}): {body}")
print("PASS: committed schema is compatible with the latest version")

incompatible = json.loads(schema_json)
incompatible["fields"].append({"name": "incompatibleRequiredField", "type": "string"})
incompatible_json = json.dumps(incompatible)

status, body = request("POST", f"/compatibility/subjects/{subject}/versions/latest",
                       {"schema": incompatible_json, "schemaType": "AVRO"})
if status // 100 != 2 or json.loads(body).get("is_compatible") is not False:
    raise SystemExit(f"FAIL: incompatible schema reported compatible ({status}): {body}")
print("PASS: incompatible schema reported is_compatible=false")

status, body = request("POST", f"/subjects/{subject}/versions?normalize=false",
                       {"schema": incompatible_json, "schemaType": "AVRO"})
if status // 100 == 2:
    raise SystemExit(f"FAIL: incompatible schema was registered unexpectedly: {body}")
print(f"PASS: incompatible schema rejected with HTTP {status}")
PY
