#!/usr/bin/env bash
# Installs Kyverno, syncs the cosign public key into the kyverno/cosign-pub
# Secret, and applies the verifyImages ClusterPolicy.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

KYVERNO_VERSION="${KYVERNO_VERSION:-v1.20.0}"
KYVERNO_INSTALL_URL="${KYVERNO_INSTALL_URL:-https://github.com/kyverno/kyverno/releases/download/${KYVERNO_VERSION}/install.yaml}"
PUB_KEY="${COSIGN_PUB_KEY:-platform/delivery/supply-chain/keys/cosign.pub}"
POLICY="platform/delivery/supply-chain/kyverno-policy.yaml"

while [ $# -gt 0 ]; do
  case "$1" in
    --pub-key) shift; PUB_KEY="${1:?--pub-key needs a value}" ;;
    --policy) shift; POLICY="${1:?--policy needs a value}" ;;
    --version)
      shift
      KYVERNO_VERSION="${1:?--version needs a value}"
      KYVERNO_INSTALL_URL="https://github.com/kyverno/kyverno/releases/download/${KYVERNO_VERSION}/install.yaml"
      ;;
    -h|--help)
      echo "usage: kyverno-install.sh [--pub-key FILE] [--policy FILE] [--version VERSION]"
      echo "env: COSIGN_PUB_KEY, KYVERNO_VERSION, KYVERNO_INSTALL_URL"
      exit 0
      ;;
    *) echo "kyverno-install: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

command -v kubectl >/dev/null 2>&1 || { echo "kyverno-install: kubectl not found" >&2; exit 1; }
[ -f "$PUB_KEY" ] || { echo "kyverno-install: public key not found at ${PUB_KEY}; run scripts/cosign-keygen.sh or pass --pub-key" >&2; exit 1; }
[ -f "$POLICY" ] || { echo "kyverno-install: policy not found at ${POLICY}" >&2; exit 1; }

if kubectl get crd clusterpolicies.kyverno.io >/dev/null 2>&1 \
  && kubectl -n kyverno get deployment kyverno-admission-controller >/dev/null 2>&1; then
  echo "kyverno-install: Kyverno already installed"
else
  echo "kyverno-install: installing Kyverno ${KYVERNO_VERSION}"
  kubectl apply --server-side --force-conflicts -f "$KYVERNO_INSTALL_URL"
  kubectl wait --for=condition=Established crd/clusterpolicies.kyverno.io --timeout=120s >/dev/null
  kubectl -n kyverno rollout status deployment/kyverno-admission-controller --timeout=300s
fi

echo "kyverno-install: syncing public key to Secret kyverno/cosign-pub"
kubectl -n kyverno create secret generic cosign-pub \
  --from-file=cosign.pub="$PUB_KEY" --dry-run=client -o yaml | kubectl apply -f - >/dev/null

kubectl apply -f platform/delivery/supply-chain/namespace.yaml >/dev/null
kubectl apply -f "$POLICY"
kubectl wait --for=condition=Ready clusterpolicy/verify-micro-demo-images --timeout=120s >/dev/null
echo "kyverno-install: ClusterPolicy verify-micro-demo-images is Ready (Enforce)"
