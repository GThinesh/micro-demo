#!/usr/bin/env bash
# Portability profiles: list, render, and inspect the Kustomize profiles that
# toggle the optional layers of the library showcase.
#
#   core           platform data plane + Istio waypoint + Kong + services + SPA
#   observability  core + OTel Collector, Prometheus, Grafana, Loki, Tempo
#   gitops         core + ArgoCD layer toggle
#   idp            core + Backstage/IDP layer toggle
#   full           core + all optional layers
#   gke            core with GCS / Cloud SQL / Grafana Cloud swaps (GKE overlay)
#
# Usage:
#   scripts/portability-profiles.sh list
#   scripts/portability-profiles.sh render <profile> [--tag <image-tag>] [--output <file>]
#   scripts/portability-profiles.sh status
#
# `render` writes YAML to stdout (or --output) and diagnostics to stderr, so
# `scripts/portability-profiles.sh render core | kubectl apply -f -` works.
# Overlays reference the canonical manifests at the repository root, so
# Kustomize runs with --load-restrictor=LoadRestrictionsNone (no duplicated
# manifests). `status` only reads the cluster.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

PROFILE_DIR="$ROOT/platform/portability/profiles"
CLOUD_DIR="$ROOT/platform/portability/cloud"

usage() {
  sed -n '2,21p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

fail() {
  echo "portability-profiles: $*" >&2
  exit 1
}

profile_dir() {
  case "$1" in
    core|observability|gitops|idp|full) printf '%s' "$PROFILE_DIR/$1" ;;
    gke|gke-free-tier) printf '%s' "$CLOUD_DIR/gke" ;;
    *) return 1 ;;
  esac
}

list_profiles() {
  cat <<'EOF'
Profiles (Kustomize overlays under platform/portability/):
  core           core platform data plane, Istio waypoint, Kong, 7 services + SPA (no optional layers)
  observability  core + OTel Collector, Prometheus, Grafana, Loki, Tempo (platform/observability)
  gitops         core + ArgoCD / environment overlay layer toggle
  idp            core + Backstage catalog/TechDocs/scaffolder layer toggle (host Node process)
  full           core + observability + gitops + idp
  gke            core + GCS swap + Cloud SQL swap + Grafana Cloud swap, GHCR images (zonal GKE free-tier overlay)

Optional layer toggle markers rendered into the dev namespace:
  portability-layer-observability, portability-layer-gitops, portability-layer-idp
EOF
}

kustomize_build() {
  local dir="$1"
  if command -v kustomize >/dev/null 2>&1; then
    kustomize build --load-restrictor LoadRestrictionsNone "$dir"
  elif command -v kubectl >/dev/null 2>&1; then
    kubectl kustomize --load-restrictor=LoadRestrictionsNone "$dir"
  else
    fail "neither kustomize nor kubectl is on PATH"
  fi
}

render_profile() {
  local profile="$1" tag="" output="" dir rendered
  shift || true
  while [ $# -gt 0 ]; do
    case "$1" in
      --tag)
        [ $# -ge 2 ] || fail "--tag requires a value"
        tag="$2"; shift 2 ;;
      --tag=*) tag="${1#--tag=}"; shift ;;
      --output|-o)
        [ $# -ge 2 ] || fail "--output requires a file path"
        output="$2"; shift 2 ;;
      --output=*) output="${1#--output=}"; shift ;;
      *) fail "unknown render argument '$1'" ;;
    esac
  done
  [ -n "$profile" ] || fail "render requires a profile name"
  dir="$(profile_dir "$profile")" || fail "unknown profile '$profile' (try: list)"
  [ -f "$dir/kustomization.yaml" ] || fail "missing kustomization at $dir"
  if [ -n "$tag" ] && ! printf '%s' "$tag" | grep -Eq '^[A-Za-z0-9._-]+$'; then
    fail "--tag must contain only letters, digits, dots, underscores or dashes"
  fi
  rendered="$(kustomize_build "$dir")"
  if [ -n "$tag" ]; then
    rendered="$(printf '%s\n' "$rendered" \
      | sed "s#\(ghcr\.io/gthinesh/micro-demo/[a-z]*\):latest#\1:${tag}#g")"
  fi
  if [ -n "$output" ]; then
    mkdir -p "$(dirname "$output")"
    printf '%s\n' "$rendered" > "$output"
    echo "portability-profiles: rendered $profile (${tag:-default images}) -> $output" >&2
  else
    printf '%s\n' "$rendered"
  fi
}

layer_deployed() {
  case "$1" in
    observability)
      command -v kubectl >/dev/null 2>&1 \
        && kubectl -n observability get deployment prometheus >/dev/null 2>&1 ;;
    gitops)
      command -v kubectl >/dev/null 2>&1 \
        && kubectl -n argocd get deployment argocd-server >/dev/null 2>&1 ;;
    idp)
      command -v curl >/dev/null 2>&1 \
        && curl -fsS --max-time 2 "${TOUR_BACKSTAGE_URL:-http://localhost:3000}/api/health" >/dev/null 2>&1 ;;
    *) return 1 ;;
  esac
}

status() {
  if ! command -v kubectl >/dev/null 2>&1; then
    fail "kubectl not found; cannot inspect cluster layers (profiles still render offline)"
  fi
  local layer state
  echo "Optional layer status (cluster: ${CLUSTER_NAME}):"
  for layer in observability gitops idp; do
    if layer_deployed "$layer"; then state="deployed"; else state="not deployed"; fi
    printf '  %-14s %s\n' "$layer" "$state"
  done
  echo
  echo "Render a profile with: scripts/portability-profiles.sh render <core|observability|gitops|idp|full|gke>"
  echo "Layer toggles: scripts/observability-up.sh / -down.sh (observability); see docs/portability.md for gitops/idp."
}

case "${1:-}" in
  list|profiles)
    list_profiles ;;
  render)
    shift
    render_profile "$@" ;;
  status)
    status ;;
  -h|--help|help)
    usage ;;
  "")
    usage >&2
    exit 2 ;;
  *)
    fail "unknown command '$1' (try: list | render <profile> | status)" ;;
esac
