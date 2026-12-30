#!/usr/bin/env bash
# Thin Argo CD Application helper using kubectl only (no argocd login needed):
#   gitops-sync.sh status [app|all]
#   gitops-sync.sh sync <app|all> [--revision REV] [--wait]
#   gitops-sync.sh wait <app> [--revision REV] [--timeout SECONDS]
#   gitops-sync.sh rollback <app> [revision] [--wait]
#   gitops-sync.sh drift-status <app>   (exit 0 when Synced, 1 otherwise)
# App aliases: dev, staging, prod, root -> micro-demo-dev etc.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

ARGOCD_NS="${ARGOCD_NAMESPACE:-argocd}"

usage() {
  sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'
}

normalize_app() {
  case "$1" in
    root|apps|app-of-apps|micro-demo-apps) echo "micro-demo-apps" ;;
    dev|micro-demo-dev) echo "micro-demo-dev" ;;
    staging|micro-demo-staging) echo "micro-demo-staging" ;;
    prod|micro-demo-prod) echo "micro-demo-prod" ;;
    *) echo "$1" ;;
  esac
}

app_field() {
  local app="$1" path="$2"
  kubectl -n "$ARGOCD_NS" get application "$app" -o jsonpath="$path" 2>/dev/null || true
}

print_app_status() {
  local app="$1"
  printf '%-22s sync=%-9s health=%-10s revision=%s\n' \
    "$app" \
    "$(app_field "$app" '{.status.sync.status}' | sed 's/^$/Unknown/')" \
    "$(app_field "$app" '{.status.health.status}' | sed 's/^$/Unknown/')" \
    "$(app_field "$app" '{.status.sync.revision}')"
}

wait_for_app() {
  local app="$1" timeout="$2" want_revision="${3:-}"
  local deadline=$((SECONDS + timeout))
  local sync="" health="" revision="" phase=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    sync="$(app_field "$app" '{.status.sync.status}')"
    health="$(app_field "$app" '{.status.health.status}')"
    revision="$(app_field "$app" '{.status.sync.revision}')"
    phase="$(app_field "$app" '{.status.operationState.phase}')"
    if [ "$sync" = "Synced" ] && [ "$health" = "Healthy" ]; then
      if [ -z "$want_revision" ] || [[ "$revision" == "$want_revision"* ]]; then
        echo "gitops-sync: $app Synced/Healthy at ${revision:-unknown}"
        return 0
      fi
    fi
    sleep 3
  done
  echo "gitops-sync: timed out waiting for $app (sync=${sync:-?} health=${health:-?} revision=${revision:-?} phase=${phase:-?})" >&2
  return 1
}

trigger_sync() {
  local app="$1" revision="${2:-}"
  local payload
  if [ -n "$revision" ]; then
    if [[ ! "$revision" =~ ^[A-Za-z0-9._/-]+$ ]]; then
      echo "gitops-sync: invalid revision '$revision'" >&2
      return 2
    fi
    payload="{\"operation\":{\"sync\":{\"prune\":true,\"revision\":\"${revision}\"}}}"
  else
    payload='{"operation":{"sync":{"prune":true}}}'
  fi
  kubectl -n "$ARGOCD_NS" patch application "$app" --type=merge -p "$payload" >/dev/null
  echo "gitops-sync: sync requested for $app${revision:+ at revision $revision}"
}

cmd="${1:-}"
[ $# -gt 0 ] && shift || true

case "$cmd" in
  status)
    if [ $# -eq 0 ] || [ "$1" = "all" ]; then
      for app in micro-demo-apps micro-demo-dev micro-demo-staging micro-demo-prod; do
        print_app_status "$app"
      done
    else
      print_app_status "$(normalize_app "$1")"
    fi
    ;;
  wait)
    [ $# -ge 1 ] || { usage >&2; exit 2; }
    app="$(normalize_app "$1")"; shift
    timeout=300; revision=""
    while [ $# -gt 0 ]; do
      case "$1" in
        --timeout) shift; timeout="${1:?--timeout needs a value}" ;;
        --revision) shift; revision="${1:?--revision needs a value}" ;;
        *) echo "gitops-sync: unknown option '$1'" >&2; exit 2 ;;
      esac
      shift
    done
    wait_for_app "$app" "$timeout" "$revision"
    ;;
  sync)
    [ $# -ge 1 ] || { usage >&2; exit 2; }
    target="$1"; shift
    revision=""; wait=0; timeout=300
    while [ $# -gt 0 ]; do
      case "$1" in
        --revision) shift; revision="${1:?--revision needs a value}" ;;
        --wait) wait=1 ;;
        --timeout) shift; timeout="${1:?--timeout needs a value}" ;;
        *) echo "gitops-sync: unknown option '$1'" >&2; exit 2 ;;
      esac
      shift
    done
    if [ "$target" = "all" ]; then
      apps="micro-demo-apps micro-demo-dev micro-demo-staging micro-demo-prod"
    else
      apps="$(normalize_app "$target")"
    fi
    for app in $apps; do
      trigger_sync "$app" "$revision"
      if [ "$wait" = 1 ]; then
        wait_for_app "$app" "$timeout" "$revision"
      fi
    done
    ;;
  rollback)
    [ $# -ge 1 ] || { usage >&2; exit 2; }
    app="$(normalize_app "$1")"; shift
    revision=""; wait=0; timeout=300
    while [ $# -gt 0 ]; do
      case "$1" in
        --wait) wait=1 ;;
        --timeout) shift; timeout="${1:?--timeout needs a value}" ;;
        -*) echo "gitops-sync: unknown option '$1'" >&2; exit 2 ;;
        *) revision="$1" ;;
      esac
      shift
    done
    if [ -z "$revision" ]; then
      revision="$(app_field "$app" '{.status.history[1].revision}')"
      if [ -z "$revision" ]; then
        echo "gitops-sync: no previous revision in Argo CD history for $app; pass a revision explicitly" >&2
        exit 1
      fi
      echo "gitops-sync: previous revision for $app is $revision"
    fi
    kubectl -n "$ARGOCD_NS" patch application "$app" --type=merge \
      -p "{\"operation\":{\"sync\":{\"prune\":true,\"revision\":\"${revision}\"}}}" >/dev/null
    echo "gitops-sync: rollback requested for $app to revision $revision"
    if [ "$wait" = 1 ]; then
      wait_for_app "$app" "$timeout" "$revision"
    fi
    ;;
  drift-status)
    [ $# -ge 1 ] || { usage >&2; exit 2; }
    app="$(normalize_app "$1")"
    state="$(app_field "$app" '{.status.sync.status}')"
    echo "$app sync=${state:-Unknown}"
    [ "$state" = "Synced" ]
    ;;
  -h|--help|"")
    usage
    [ -n "$cmd" ] || exit 2
    ;;
  *)
    echo "gitops-sync: unknown command '$cmd'" >&2
    usage >&2
    exit 2
    ;;
esac
