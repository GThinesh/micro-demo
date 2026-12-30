#!/usr/bin/env bash
# Live proof for ticket 22:
# 1. scales a dev Deployment out of band, waits for Argo CD to report OutOfSync,
#    syncs it back and verifies the Git-desired replicas are restored.
# 2. rolls the dev Application back to its previous Argo CD history revision and
#    verifies Argo CD reports that revision as Synced/Healthy.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

APP="dev"
DEPLOYMENT="frontend"
EXPECTED_REPLICAS=1
DO_ROLLBACK=1
REQUIRE_ROLLBACK=0
REVISION=""
TIMEOUT=180

while [ $# -gt 0 ]; do
  case "$1" in
    --app) shift; APP="${1:?--app needs a value}" ;;
    --deployment) shift; DEPLOYMENT="${1:?--deployment needs a value}" ;;
    --expected-replicas) shift; EXPECTED_REPLICAS="${1:?--expected-replicas needs a value}" ;;
    --revision) shift; REVISION="${1:?--revision needs a value}" ;;
    --no-rollback) DO_ROLLBACK=0 ;;
    --require-rollback) REQUIRE_ROLLBACK=1 ;;
    --timeout) shift; TIMEOUT="${1:?--timeout needs a value}" ;;
    -h|--help)
      echo "usage: gitops-drift-proof.sh [--app dev] [--deployment frontend] [--expected-replicas 1] [--revision REV] [--no-rollback] [--require-rollback]"
      exit 0
      ;;
    *) echo "gitops-drift-proof: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

case "$APP" in
  dev|micro-demo-dev) NAMESPACE="dev"; APP_FULL="micro-demo-dev" ;;
  staging|micro-demo-staging) NAMESPACE="staging"; APP_FULL="micro-demo-staging" ;;
  prod|micro-demo-prod) NAMESPACE="prod"; APP_FULL="micro-demo-prod" ;;
  *) echo "gitops-drift-proof: app must be dev, staging or prod" >&2; exit 2 ;;
esac

fail() { echo "FAIL: $*" >&2; exit 1; }

echo "gitops-drift-proof: waiting for $APP_FULL to be Synced/Healthy"
bash scripts/gitops-sync.sh wait "$APP_FULL" --timeout "$TIMEOUT"

# --- Drift detection and revert -------------------------------------------
current="$(kubectl -n "$NAMESPACE" get deployment "$DEPLOYMENT" -o jsonpath='{.spec.replicas}')"
drift="$((EXPECTED_REPLICAS + 1))"
[ "$drift" = "$current" ] && drift="$((EXPECTED_REPLICAS + 2))"
echo "gitops-drift-proof: scaling $NAMESPACE/$DEPLOYMENT from $current to $drift replicas out of band"
kubectl -n "$NAMESPACE" scale "deployment/$DEPLOYMENT" --replicas="$drift" >/dev/null

deadline=$((SECONDS + TIMEOUT))
sync_state=""
while [ "$SECONDS" -lt "$deadline" ]; do
  sync_state="$(kubectl -n argocd get application "$APP_FULL" -o jsonpath='{.status.sync.status}' 2>/dev/null || true)"
  [ "$sync_state" = "OutOfSync" ] && break
  sleep 3
done
[ "$sync_state" = "OutOfSync" ] || fail "expected $APP_FULL to report OutOfSync after manual drift (got '${sync_state:-Unknown}')"
echo "PASS: manual kubectl drift detected as OutOfSync by Argo CD ($APP_FULL)"

bash scripts/gitops-sync.sh sync "$APP_FULL" --wait --timeout "$TIMEOUT"
replicas_after="$(kubectl -n "$NAMESPACE" get deployment "$DEPLOYMENT" -o jsonpath='{.spec.replicas}')"
[ "$replicas_after" = "$EXPECTED_REPLICAS" ] || fail "sync did not restore replicas/$DEPLOYMENT to $EXPECTED_REPLICAS (got $replicas_after)"
sync_state="$(kubectl -n argocd get application "$APP_FULL" -o jsonpath='{.status.sync.status}')"
[ "$sync_state" = "Synced" ] || fail "application is not Synced after drift revert (got $sync_state)"
echo "PASS: Argo CD sync reverted drift; $DEPLOYMENT back to $EXPECTED_REPLICAS replicas"

# --- Rollback to previous revision ----------------------------------------
if [ "$DO_ROLLBACK" != 1 ]; then
  echo "gitops-drift-proof: rollback check skipped (--no-rollback)"
  exit 0
fi

if [ -z "$REVISION" ]; then
  REVISION="$(kubectl -n argocd get application "$APP_FULL" -o jsonpath='{.status.history[1].revision}' 2>/dev/null || true)"
fi
if [ -z "$REVISION" ]; then
  if [ "$REQUIRE_ROLLBACK" = 1 ]; then
    fail "no previous revision in Argo CD history for $APP_FULL; make two overlay syncs or pass --revision"
  fi
  echo "SKIP: rollback check needs a previous Argo CD history entry (make two syncs or pass --revision)"
  exit 0
fi

automated="$(kubectl -n argocd get application "$APP_FULL" -o jsonpath='{.spec.syncPolicy.automated}' 2>/dev/null || true)"
resume_auto=0
if [ -n "$automated" ]; then
  echo "gitops-drift-proof: temporarily disabling automated sync during rollback check"
  kubectl -n argocd patch application "$APP_FULL" --type=merge -p '{"spec":{"syncPolicy":{"automated":null}}}' >/dev/null
  resume_auto=1
fi
restore_auto() {
  if [ "$resume_auto" = 1 ]; then
    kubectl -n argocd patch application "$APP_FULL" --type=merge \
      -p '{"spec":{"syncPolicy":{"automated":{"prune":true,"selfHeal":true}}}}' >/dev/null 2>&1 || true
  fi
}
trap restore_auto EXIT

echo "gitops-drift-proof: rolling back $APP_FULL to previous revision $REVISION"
bash scripts/gitops-sync.sh rollback "$APP_FULL" "$REVISION" --wait --timeout "$TIMEOUT"
synced_revision="$(kubectl -n argocd get application "$APP_FULL" -o jsonpath='{.status.sync.revision}')"
case "$synced_revision" in
  "$REVISION"*) ;;
  *) fail "rollback did not restore revision $REVISION (cluster reports '${synced_revision:-none}')" ;;
esac
health="$(kubectl -n argocd get application "$APP_FULL" -o jsonpath='{.status.health.status}')"
[ "$health" = "Healthy" ] || fail "rollback revision is not Healthy (got '${health:-Unknown}')"
echo "PASS: Argo CD rollback restored previous revision $REVISION (Synced/Healthy)"

restore_auto
resume_auto=0
echo "gitops-drift-proof: drift and rollback checks passed"
