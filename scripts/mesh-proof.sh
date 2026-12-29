#!/usr/bin/env bash
# Proves Istio ambient STRICT mTLS enforcement end-to-end:
# - ambient + waypoint + STRICT PeerAuthentication are configured for dev
# - a non-mesh pod calling Catalog is denied, while an ambient pod succeeds
# - ztunnel/waypoint expose SPIFFE identities and mutual_tls traffic
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

INSIDE_POD="mesh-proof-inside-$$"
OUTSIDE_POD="mesh-proof-outside-$$"
TMP_DIR="$(mktemp -d)"
PF_PIDS=()

cleanup() {
  local pid
  for pid in "${PF_PIDS[@]:-}"; do
    if [ -n "$pid" ]; then
      kill "$pid" 2>/dev/null || true
    fi
  done
  kubectl -n dev delete pod "$INSIDE_POD" --ignore-not-found --wait=false >/dev/null 2>&1 || true
  kubectl -n default delete pod "$OUTSIDE_POD" --ignore-not-found --wait=false >/dev/null 2>&1 || true
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

jsonpath() {
  kubectl get namespace "$1" -o jsonpath="$2" 2>/dev/null || true
}

# 1. Ambient installation and enrollment
kubectl -n istio-system get deployment istiod >/dev/null 2>&1 \
  || fail "Istio control plane (istiod) is not installed"
kubectl -n istio-system get daemonset ztunnel >/dev/null 2>&1 \
  || fail "ztunnel daemonset is not installed"
kubectl -n istio-system get daemonset istio-cni-node >/dev/null 2>&1 \
  || fail "istio-cni daemonset is not installed"

dev_mode="$(jsonpath dev '{.metadata.labels.istio\.io/dataplane-mode}')"
[ "$dev_mode" = "ambient" ] || fail "dev namespace is not enrolled in ambient mode (got '$dev_mode')"
dev_waypoint="$(jsonpath dev '{.metadata.labels.istio\.io/use-waypoint}')"
[ "$dev_waypoint" = "waypoint" ] || fail "dev namespace has no waypoint binding (got '$dev_waypoint')"
kubectl -n dev get gateway waypoint >/dev/null 2>&1 || fail "dev waypoint Gateway missing"
kubectl -n dev rollout status deployment/waypoint --timeout=120s >/dev/null 2>&1 \
  || fail "dev waypoint Deployment is not ready"
ktls="$(kubectl -n dev get peerauthentication default -o jsonpath='{.spec.mtls.mode}' 2>/dev/null || true)"
[ "$ktls" = "STRICT" ] || fail "dev PeerAuthentication is not STRICT (got '$ktls')"
outside_mode="$(jsonpath default '{.metadata.labels.istio\.io/dataplane-mode}')"
[ "$outside_mode" != "ambient" ] || fail "default namespace must stay outside the mesh for the denial proof"
echo "PASS: Istio ambient installed; dev enrolled with waypoint and STRICT PeerAuthentication"

# 2. Mesh identity and authorization visible via ztunnel config
istioctl ztunnel-config workloads -o json > "$TMP_DIR/ztunnel-workloads.json"
if ! python3 - "$TMP_DIR/ztunnel-workloads.json" <<'PY'
import json, sys

workloads = json.load(open(sys.argv[1]))
catalog = [
    w for w in workloads
    if w.get("namespace") == "dev" and w.get("workloadName") == "catalog"
]
if not catalog:
    raise SystemExit("catalog workload is not enrolled in ztunnel")
w = catalog[0]
if w.get("protocol") != "HBONE":
    raise SystemExit(f"catalog protocol is {w.get('protocol')!r}, expected HBONE")
if w.get("trustDomain") != "cluster.local":
    raise SystemExit(f"catalog trust domain is {w.get('trustDomain')!r}")
policies = w.get("authorizationPolicies") or []
if not any("strict" in p.lower() for p in policies):
    raise SystemExit(f"catalog has no strict authorization policy: {policies}")
identity = f"spiffe://{w['trustDomain']}/ns/{w['namespace']}/sa/{w['serviceAccount']}"
print(f"PASS: ztunnel shows catalog protocol={w['protocol']} identity={identity} policies={policies}")
PY
then
  fail "ztunnel workload identity/authorization check failed"
fi

# 3. Behavioral proof: ambient client succeeds, unmeshed client is denied
kubectl -n dev delete pod "$INSIDE_POD" --ignore-not-found --wait=true >/dev/null 2>&1 || true
kubectl -n default delete pod "$OUTSIDE_POD" --ignore-not-found --wait=true >/dev/null 2>&1 || true
kubectl -n dev run "$INSIDE_POD" --image=nginx:1.30.9-alpine --image-pull-policy=IfNotPresent \
  --restart=Never --labels=app=mesh-proof-inside --command -- sleep 600 >/dev/null
kubectl -n default run "$OUTSIDE_POD" --image=nginx:1.30.9-alpine --image-pull-policy=IfNotPresent \
  --restart=Never --labels=app=mesh-proof-outside --command -- sleep 600 >/dev/null
kubectl -n dev wait --for=condition=Ready pod/"$INSIDE_POD" --timeout=120s >/dev/null \
  || fail "mesh client pod did not become ready"
kubectl -n default wait --for=condition=Ready pod/"$OUTSIDE_POD" --timeout=120s >/dev/null \
  || fail "non-mesh client pod did not become ready"

catalog_url="http://catalog.dev.svc.cluster.local:8080/api/catalog/books"
mesh_body="$(kubectl -n dev exec "$INSIDE_POD" -- timeout 15 wget -qO- "$catalog_url")" \
  || fail "ambient mesh pod call to Catalog failed"
if ! grep -q '"isbn"' <<< "$mesh_body"; then
  fail "ambient mesh pod received an unexpected Catalog response: $mesh_body"
fi
echo "PASS: mesh pod (dev/ambient) called Catalog successfully ($(wc -c <<< "$mesh_body" | tr -d ' ') bytes)"

set +e
outside_out="$(kubectl -n default exec "$OUTSIDE_POD" -- timeout 10 wget -T 5 -qO- "$catalog_url" 2>&1)"
outside_rc=$?
set -e
if [ "$outside_rc" -eq 0 ] || grep -q '"isbn"' <<< "$outside_out"; then
  fail "non-mesh pod call to Catalog was unexpectedly accepted (rc=$outside_rc): $outside_out"
fi
echo "PASS: non-mesh pod (default namespace, no SPIFFE identity) was denied (exit $outside_rc)"

# 4. mTLS identity/traffic observable in waypoint and ztunnel metrics
scrape() {
  local namespace="$1" target="$2" local_port="$3" path="$4" out_file="$5"
  local pid i
  kubectl -n "$namespace" port-forward "$target" "${local_port}:15020" --address=127.0.0.1 \
    >"$TMP_DIR/port-forward.log" 2>&1 &
  pid=$!
  PF_PIDS+=("$pid")
  for i in $(seq 1 40); do
    if curl -fsS "http://127.0.0.1:${local_port}${path}" -o "$out_file" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
      return 0
    fi
    sleep 0.5
  done
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  return 1
}

sleep 1
scrape dev deploy/waypoint 18020 /stats/prometheus "$TMP_DIR/waypoint.metrics" \
  || fail "could not scrape waypoint metrics"
if ! grep '^istio_requests_total' "$TMP_DIR/waypoint.metrics" \
  | grep 'source_workload="'"$INSIDE_POD"'"' \
  | grep 'destination_service="catalog.dev.svc.cluster.local"' \
  | grep 'connection_security_policy="mutual_tls"' \
  | grep 'response_code="200"' \
  | grep -q .; then
  fail "waypoint metrics do not show mTLS 200 traffic from $INSIDE_POD to catalog"
fi
echo "PASS: waypoint metrics show mutual_tls HTTP 200 from spiffe://cluster.local/ns/dev/sa/default to catalog"

scrape istio-system ds/ztunnel 18021 /metrics "$TMP_DIR/ztunnel.metrics" \
  || fail "could not scrape ztunnel metrics"
if ! grep '^istio_tcp_connections_opened_total' "$TMP_DIR/ztunnel.metrics" \
  | grep 'source_workload="'"$INSIDE_POD"'"' \
  | grep 'destination_service="catalog.dev.svc.cluster.local"' \
  | grep 'connection_security_policy="mutual_tls"' \
  | grep 'source_principal="spiffe://cluster.local/ns/dev/sa/default"' \
  | grep -q .; then
  fail "ztunnel metrics do not show mTLS traffic from $INSIDE_POD to catalog"
fi
echo "PASS: ztunnel metrics show mutual_tls connections with SPIFFE identity spiffe://cluster.local/ns/dev/sa/default"

echo "mesh-proof: STRICT mTLS denial, mesh acceptance, waypoint L7 and identity telemetry all OK"
