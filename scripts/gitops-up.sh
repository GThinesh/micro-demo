#!/usr/bin/env bash
# Installs Argo CD into the local kind cluster and registers the app-of-apps
# Application that syncs platform/gitops/apps (dev/staging/prod Applications).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

ARGOCD_VERSION="${ARGOCD_VERSION:-v3.6.7}"
ARGOCD_INSTALL_URL="${ARGOCD_INSTALL_URL:-https://raw.githubusercontent.com/argoproj/argo-cd/${ARGOCD_VERSION}/manifests/install.yaml}"
WAIT=0

while [ $# -gt 0 ]; do
  case "$1" in
    --wait) WAIT=1 ;;
    --version)
      shift
      [ $# -gt 0 ] && ARGOCD_VERSION="$1" || { echo "gitops-up: --version needs a value" >&2; exit 2; }
      ARGOCD_INSTALL_URL="https://raw.githubusercontent.com/argoproj/argo-cd/${ARGOCD_VERSION}/manifests/install.yaml"
      ;;
    -h|--help)
      echo "usage: gitops-up.sh [--wait] [--version VERSION]"
      exit 0
      ;;
    *) echo "gitops-up: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

command -v kubectl >/dev/null 2>&1 || { echo "gitops-up: kubectl not found; run make up first" >&2; exit 1; }

if ! kubectl get namespace argocd >/dev/null 2>&1; then
  echo "gitops-up: creating namespace argocd"
  kubectl create namespace argocd
fi

if kubectl -n argocd get deployment argocd-server >/dev/null 2>&1; then
  echo "gitops-up: Argo CD already installed"
else
  echo "gitops-up: installing Argo CD ${ARGOCD_VERSION}"
  kubectl apply --server-side --force-conflicts -n argocd -f "$ARGOCD_INSTALL_URL"
  kubectl -n argocd rollout status deployment/argocd-server --timeout=300s
  kubectl -n argocd rollout status deployment/argocd-repo-server --timeout=300s
  kubectl -n argocd rollout status statefulset/argocd-application-controller --timeout=300s
fi

if kubectl get crd applications.argoproj.io >/dev/null 2>&1; then
  kubectl wait --for=condition=Established crd/applications.argoproj.io --timeout=120s >/dev/null
fi

echo "gitops-up: applying Argo CD kustomize build options"
kubectl apply -f platform/gitops/argocd/argocd-cm.yaml
kubectl -n argocd rollout restart deployment/argocd-repo-server >/dev/null
kubectl -n argocd rollout status deployment/argocd-repo-server --timeout=180s

echo "gitops-up: applying AppProject and app-of-apps"
kubectl apply -f platform/gitops/argocd/appproject.yaml
kubectl apply -f platform/gitops/argocd/app-of-apps.yaml

if [ "$WAIT" = 1 ]; then
  bash scripts/gitops-sync.sh wait micro-demo-apps --timeout 240
  bash scripts/gitops-sync.sh wait dev --timeout 240
fi

echo "gitops-up: Argo CD ${ARGOCD_VERSION} ready; app-of-apps 'micro-demo-apps' manages dev, staging and prod"
echo "gitops-up: UI: kubectl -n argocd port-forward svc/argocd-server 8080:443 (admin password: kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d)"
