#!/usr/bin/env bash
# Offline portability check: renders every profile and the GKE free-tier
# overlay through Kustomize, asserts the layer toggles and cloud swaps behave
# as documented, and verifies the portability/tour docs exist.
# Needs no cluster (Kustomize runs locally). Requires python3 with PyYAML.
#
# Usage: scripts/portability-check.sh [--verbose]
# Env:   PORTABILITY_ROOT  override repo root (used by tests)
set -euo pipefail

ROOT="${PORTABILITY_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
VERBOSE=0
for arg in "$@"; do
  case "$arg" in
    --verbose|-v) VERBOSE=1 ;;
    -h|--help)
      sed -n '2,8p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
      exit 0 ;;
    *) echo "portability-check: unknown argument '$arg'" >&2; exit 2 ;;
  esac
done

FAILURES=0
PASSES=0
ok() { PASSES=$((PASSES + 1)); echo "PASS: $*"; }
bad() { FAILURES=$((FAILURES + 1)); echo "FAIL: $*" >&2; }

if ! command -v python3 >/dev/null 2>&1 || ! python3 -c 'import yaml' >/dev/null 2>&1; then
  echo "portability-check: python3 with PyYAML is required" >&2
  exit 2
fi

kustomize_build() {
  local dir="$1"
  if command -v kustomize >/dev/null 2>&1; then
    kustomize build --load-restrictor LoadRestrictionsNone "$dir"
  elif command -v kubectl >/dev/null 2>&1; then
    kubectl kustomize --load-restrictor=LoadRestrictionsNone "$dir"
  else
    echo "neither kustomize nor kubectl is on PATH" >&2
    return 1
  fi
}

TMP_DIR="$(mktemp -d)"
cleanup() { rm -rf "$TMP_DIR"; }
trap cleanup EXIT

render_profile() {
  local name="$1"
  local dir="$2"
  local out="$TMP_DIR/$name.yaml"
  if [ ! -f "$dir/kustomization.yaml" ]; then
    bad "profile $name has no kustomization.yaml at $dir"
    return 0
  fi
  if ! kustomize_build "$dir" > "$out" 2> "$TMP_DIR/$name.err"; then
    bad "profile $name failed to render through Kustomize: $(head -n 2 "$TMP_DIR/$name.err" | tr '\n' ' ')"
    return 0
  fi
  if ! grep -q '^kind:' "$out"; then
    bad "profile $name rendered no Kubernetes resources"
    return 0
  fi
  ok "profile $name renders through Kustomize ($(grep -c '^kind:' "$out") resources)"
}

for profile in core observability gitops idp full; do
  render_profile "$profile" "$ROOT/platform/portability/profiles/$profile"
done
render_profile gke "$ROOT/platform/portability/cloud/gke"

VALIDATION_OUT="$TMP_DIR/validation.txt"
python3 - "$ROOT" "$TMP_DIR" > "$VALIDATION_OUT" <<'PY'
import sys
from pathlib import Path

import yaml

root = Path(sys.argv[1])
rendered = Path(sys.argv[2])
issues = []
checks = []


def check(condition, message):
    checks.append(message)
    if not condition:
        issues.append(message)


def load(name):
    path = rendered / f"{name}.yaml"
    if not path.exists() or not path.read_text(encoding="utf-8").strip():
        return []
    return [doc for doc in yaml.safe_load_all(path.read_text(encoding="utf-8")) if doc]


def find(docs, kind, name=None, namespace=None):
    for doc in docs:
        if doc.get("kind") != kind:
            continue
        meta = doc.get("metadata") or {}
        if name is not None and meta.get("name") != name:
            continue
        if namespace is not None and meta.get("namespace") != namespace:
            continue
        return doc
    return None


def markers(docs):
    return sorted(
        (doc.get("metadata") or {}).get("name", "")
        for doc in docs
        if doc.get("kind") == "ConfigMap"
        and (doc.get("metadata") or {}).get("name", "").startswith("portability-layer-")
    )


def env_entry(doc, var):
    containers = (((doc or {}).get("spec") or {}).get("template") or {}).get("spec", {}).get("containers") or []
    if not containers:
        return None
    for entry in containers[0].get("env") or []:
        if entry.get("name") == var:
            return entry
    return None


core = load("core")
obs = load("observability")
gitops = load("gitops")
idp = load("idp")
full = load("full")
gke = load("gke")

# --- core profile -----------------------------------------------------------
for svc in ["catalog", "search", "members", "circulation", "fines", "notifications", "bff", "frontend"]:
    check(find(core, "Deployment", svc, "dev") is not None, f"core includes Deployment/{svc} in dev")
check(find(core, "StatefulSet", "postgres", "dev") is not None, "core includes local StatefulSet/postgres")
check(find(core, "StatefulSet", "minio", "dev") is not None, "core includes local StatefulSet/minio")
check(markers(core) == [], "core has no optional layer toggles")
check(find(core, "Namespace", "observability") is None, "core excludes the observability namespace")
check(find(core, "Deployment", "prometheus", "observability") is None, "core excludes Prometheus")

# --- optional layer toggles -------------------------------------------------
check(markers(obs) == ["portability-layer-observability"], "observability profile enables only the observability layer")
check(find(obs, "Deployment", "prometheus", "observability") is not None, "observability profile includes Prometheus")
check(find(obs, "Deployment", "grafana", "observability") is not None, "observability profile includes Grafana")
check(find(obs, "Deployment", "otel-collector", "observability") is not None, "observability profile includes OTel Collector")
check(markers(gitops) == ["portability-layer-gitops"], "gitops profile enables only the gitops layer")
check(markers(idp) == ["portability-layer-idp"], "idp profile enables only the idp layer")
check(
    markers(full)
    == ["portability-layer-gitops", "portability-layer-idp", "portability-layer-observability"],
    "full profile enables observability, gitops and idp layers",
)
check(find(full, "Deployment", "prometheus", "observability") is not None, "full profile includes the observability stack")
check(find(full, "Deployment", "catalog", "dev") is not None, "full profile keeps the core services")

# --- GKE free-tier cloud swap overlay --------------------------------------
check(find(gke, "StatefulSet", "postgres", "dev") is None, "gke overlay removes the local Postgres StatefulSet")
check(find(gke, "StatefulSet", "minio", "dev") is None, "gke overlay removes the local MinIO StatefulSet")
check(find(gke, "ConfigMap", "postgres-init", "dev") is None, "gke overlay removes the local Postgres init ConfigMap")
check(find(gke, "Service", "minio", "dev") is None, "gke overlay removes the MinIO Service")

proxy = find(gke, "Deployment", "cloud-sql-proxy", "dev")
check(proxy is not None, "gke overlay adds Deployment/cloud-sql-proxy")
if proxy is not None:
    container = proxy["spec"]["template"]["spec"]["containers"][0]
    args = container.get("args") or []
    check("--private-ip" in args, "Cloud SQL proxy uses private IP")
    check(any("PROJECT_ID:REGION:INSTANCE" in str(arg) for arg in args), "Cloud SQL proxy keeps the documented instance placeholder")
    check(container.get("image", "").startswith("gcr.io/cloud-sql-connectors/cloud-sql-proxy:"), "Cloud SQL proxy uses the official image")
sa = find(gke, "ServiceAccount", "cloud-sql-proxy", "dev")
check(
    sa is not None
    and "iam.gke.io/gcp-service-account" in (sa.get("metadata", {}).get("annotations") or {}),
    "Cloud SQL proxy ServiceAccount carries the Workload Identity annotation",
)
pg_service = find(gke, "Service", "postgres", "dev")
check(
    pg_service is not None and (pg_service.get("spec", {}).get("selector") or {}).get("app") == "cloud-sql-proxy",
    "gke overlay re-points Service/postgres at cloud-sql-proxy",
)

for svc, db in [("catalog", "catalog"), ("circulation", "circulation")]:
    dep = find(gke, "Deployment", svc, "dev")
    check(dep is not None, f"gke overlay keeps Deployment/{svc}")
    if dep is None:
        continue
    endpoint = env_entry(dep, "S3_ENDPOINT")
    region = env_entry(dep, "S3_REGION")
    access = env_entry(dep, "S3_ACCESS_KEY")
    secret = env_entry(dep, "S3_SECRET_KEY")
    check(endpoint is not None and endpoint.get("value") == "https://storage.googleapis.com", f"gke {svc} S3_ENDPOINT points at GCS")
    check(region is not None and region.get("value") == "auto", f"gke {svc} S3_REGION is auto (GCS)")
    check(
        access is not None
        and (access.get("valueFrom", {}).get("secretKeyRef") or {}).get("name") == "gcs-hmac-credentials"
        and (access.get("valueFrom", {}).get("secretKeyRef") or {}).get("key") == "ACCESS_ID",
        f"gke {svc} S3_ACCESS_KEY reads gcs-hmac-credentials/ACCESS_ID",
    )
    check(
        secret is not None
        and (secret.get("valueFrom", {}).get("secretKeyRef") or {}).get("name") == "gcs-hmac-credentials"
        and (secret.get("valueFrom", {}).get("secretKeyRef") or {}).get("key") == "SECRET",
        f"gke {svc} S3_SECRET_KEY reads gcs-hmac-credentials/SECRET",
    )
    db_url = env_entry(dep, "DB_URL")
    check(
        db_url is not None and db_url.get("value") == f"jdbc:postgresql://postgres:5432/{db}",
        f"gke {svc} keeps the unchanged Postgres JDBC URL via the proxy Service",
    )

for svc in ["catalog", "search", "members", "circulation", "fines", "notifications", "bff", "frontend"]:
    dep = find(gke, "Deployment", svc, "dev")
    if dep is None:
        continue
    container = dep["spec"]["template"]["spec"]["containers"][0]
    check(
        container.get("image", "").startswith("ghcr.io/gthinesh/micro-demo/"),
        f"gke {svc} image comes from GHCR",
    )
    check(container.get("imagePullPolicy") == "IfNotPresent", f"gke {svc} imagePullPolicy is IfNotPresent")

for cm in ["portability-gcs-swap", "portability-cloudsql-swap", "portability-grafana-cloud-swap"]:
    check(find(gke, "ConfigMap", cm, "dev") is not None, f"gke overlay includes ConfigMap/{cm}")

# --- docs -------------------------------------------------------------------
portability_doc = root / "docs" / "portability.md"
check(portability_doc.exists(), "docs/portability.md exists")
if portability_doc.exists():
    text = portability_doc.read_text(encoding="utf-8").lower()
    for phrase in [
        "gke",
        "zonal",
        "free tier",
        "gcs",
        "cloud sql",
        "grafana cloud",
        "load-restrictor",
        "gcs-hmac-credentials",
        "cloud-sql-proxy",
        "grafana-cloud-otel",
        "observability",
        "gitops",
        "idp",
    ]:
        check(phrase in text, f"docs/portability.md documents '{phrase}'")
    for profile in ["core", "observability", "gitops", "idp", "full", "gke"]:
        check(profile in text, f"docs/portability.md mentions profile '{profile}'")

tour_doc = root / "docs" / "tour.md"
check(tour_doc.exists(), "docs/tour.md exists")
if tour_doc.exists():
    text = tour_doc.read_text(encoding="utf-8").lower()
    for concept in [
        "decomposition",
        "synchronous",
        "asynchronous",
        "api gateway",
        "load balancing",
        "service mesh",
        "identity",
        "polyglot",
        "supply chain",
        "gitops",
        "internal developer platform",
        "observability",
        "resilience",
        "contract",
        "portability",
    ]:
        check(concept in text, f"docs/tour.md covers concept '{concept}'")
    for evidence in ["make test-mesh", "make test-vault-pii", "scripts/tour.sh", "docs/tour-scenarios.md"]:
        check(evidence in text, f"docs/tour.md points to evidence '{evidence}'")

scenarios_doc = root / "docs" / "tour-scenarios.md"
check(scenarios_doc.exists(), "docs/tour-scenarios.md exists")
if scenarios_doc.exists():
    text = scenarios_doc.read_text(encoding="utf-8")
    for number in range(1, 12):
        check(
            f"scripts/tour.sh {number}" in text,
            f"docs/tour-scenarios.md lists how to run scenario {number}",
        )
    check("pass" in text.lower(), "docs/tour-scenarios.md records a pass status")
    check(
        "skip" in text.lower() or "pending" in text.lower(),
        "docs/tour-scenarios.md records skip/pending status for optional layers",
    )
    check("2026-12-30" in text, "docs/tour-scenarios.md is dated 2026-12-30")

glossary = root / "GLOSSARY.md"
check(glossary.exists(), "GLOSSARY.md exists at the repo root")
if glossary.exists():
    text = glossary.read_text(encoding="utf-8").lower()
    for term in ["book", "copy", "loan", "hold", "fine", "member", "borrow saga", "outbox", "circuit breaker"]:
        check(term in text, f"GLOSSARY.md defines '{term}'")
adr_dir = root / "docs" / "adr"
adrs = sorted(adr_dir.glob("*.md")) if adr_dir.exists() else []
check(len(adrs) >= 1, "docs/adr/ contains at least one ADR")
if adrs:
    combined = "\n".join(path.read_text(encoding="utf-8") for path in adrs).lower()
    for phrase in ["status", "context", "decision", "consequences"]:
        check(phrase in combined, f"ADR records include '{phrase}'")

for message in issues:
    print(f"ISSUE: {message}")
print(f"SUMMARY {len(checks) - len(issues)} {len(issues)} {len(checks)}")
PY

while IFS= read -r line; do
  case "$line" in
    ISSUE:*) echo "  - ${line#ISSUE: }" >&2 ;;
    SUMMARY\ *)
      read -r _ passed failed total <<< "$line"
      PASSES=$((PASSES + passed))
      FAILURES=$((FAILURES + failed))
      echo "check assertions: $passed/$total passed, $failed failed" ;;
    *) [ "$VERBOSE" = 1 ] && echo "$line" ;;
  esac
done < "$VALIDATION_OUT"

echo
echo "portability-check: $PASSES passed, $FAILURES failed"
[ "$FAILURES" -eq 0 ]
