#!/usr/bin/env bash
# Lightweight tests for ticket 24 (supply chain). No cluster/registry required:
# YAML/JSON assertions plus stubbed trivy, syft, cosign, podman and kubectl.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

TEMP_DIRS=()
CLEANUP_PATHS=()
cleanup() {
  local dir
  for dir in "${TEMP_DIRS[@]:-}"; do
    [ -n "$dir" ] && rm -rf "$dir"
  done
  for dir in "${CLEANUP_PATHS[@]:-}"; do
    [ -n "$dir" ] && rm -rf "$dir"
  done
}
trap cleanup EXIT

make_temp_dir() {
  local dir
  dir="$(mktemp -d)"
  TEMP_DIRS+=("$dir")
  printf '%s' "$dir"
}

write_stub() {
  local dir="$1" tool="$2"
  cat > "$dir/$tool"
  chmod +x "$dir/$tool"
}

STUB_DIR="$(make_temp_dir)"

write_stub "$STUB_DIR" kubectl <<'STUB'
#!/bin/sh
echo "kubectl $*" >> "$STUB_STATE/calls.log"
args="$*"
case "$args" in
  *"get clusterpolicy verify-micro-demo-images"*)
    [ -f "$STUB_STATE/policy" ] && exit 0 || exit 1 ;;
  *"get crd clusterpolicies.kyverno.io"*)
    [ -f "$STUB_STATE/kyverno" ] && exit 0 || exit 1 ;;
  *"get deployment kyverno-admission-controller"*)
    [ -f "$STUB_STATE/kyverno" ] && exit 0 || exit 1 ;;
  *"apply --server-side --force-conflicts -f https://github.com/kyverno/kyverno"*)
    touch "$STUB_STATE/kyverno"; exit 0 ;;
  *"create secret generic cosign-pub"*)
    echo "apiVersion: v1"; echo "kind: Secret" ;;
  *"apply -f platform/delivery/supply-chain/kyverno-policy.yaml"*)
    touch "$STUB_STATE/policy"; exit 0 ;;
  *"get namespace supply-chain"*)
    [ -f "$STUB_STATE/ns" ] && exit 0 || exit 1 ;;
  *"create namespace supply-chain"*)
    touch "$STUB_STATE/ns"; exit 0 ;;
  *"run "*"unsigned-demo"*|*"run "*"unsigned-check"*)
    if [ -n "${STUB_ADMIT_UNSIGNED:-}" ]; then exit 0; fi
    echo 'Error from server: admission webhook "mutate.kyverno.svc-fail" denied the request: image verification failed: failed to verify image signature' >&2
    exit 1 ;;
  *"run "*"signed-check"*|*"run "*"signed-demo"*)
    if [ -n "${STUB_REJECT_SIGNED:-}" ]; then
      echo 'Error from server: admission webhook "mutate.kyverno.svc-fail" denied the request: image verification failed' >&2
      exit 1
    fi
    exit 0 ;;
  *"get pod signed-check"*)
    echo "localhost:5001/micro-demo/signed-demo@sha256:abc123" ;;
  *"get pod unsigned-check"*)
    [ -f "$STUB_STATE/unsigned-pod" ] && exit 0 || exit 1 ;;
  *"wait --for=condition=Ready"*)
    exit 0 ;;
  *"delete pod"*)
    exit 0 ;;
esac
exit 0
STUB

write_stub "$STUB_DIR" podman <<'STUB'
#!/bin/sh
echo "podman $*" >> "$STUB_STATE/calls.log"
exit 0
STUB

write_stub "$STUB_DIR" cosign <<'STUB'
#!/bin/sh
echo "cosign $*" >> "$STUB_STATE/calls.log"
case "$1" in
  generate-key-pair)
    prefix=""; prev=""
    for a in "$@"; do
      [ "$prev" = "--output-key-prefix" ] && prefix="$a"
      prev="$a"
    done
    [ -n "$prefix" ] || { echo "stub cosign: missing --output-key-prefix" >&2; exit 1; }
    echo "STUB-PRIVATE-KEY" > "${prefix}.key"
    echo "STUB-PUBLIC-KEY" > "${prefix}.pub"
    ;;
esac
exit 0
STUB

write_stub "$STUB_DIR" syft <<'STUB'
#!/bin/sh
echo "syft $*" >> "$STUB_STATE/calls.log"
[ "${SYFT_REGISTRY_INSECURE_USE_HTTP:-}" = "true" ] && echo "syft-insecure-http" >> "$STUB_STATE/calls.log"
exit 0
STUB

write_stub "$STUB_DIR" trivy <<'STUB'
#!/bin/sh
echo "trivy $*" >> "$STUB_STATE/calls.log"
fail=0; prev=""
for a in "$@"; do
  [ "$prev" = "--exit-code" ] && [ "$a" = "1" ] && fail=1
  prev="$a"
done
if [ -n "${STUB_TRIVY_FAIL:-}" ] && [ "$fail" = 1 ]; then
  echo "trivy: vulnerabilities found" >&2
  exit 1
fi
exit 0
STUB

new_case() {
  STATE_DIR="$(make_temp_dir)"
  TEST_HOME="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
}

run_script() {
  local script="$1"
  shift
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/$script" "$@" > "$OUT" 2>&1
}

run_script_env() {
  local script="$1"
  shift
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" "$@" \
    bash "$ROOT/scripts/$script" "${EXTRA_ARGS[@]}" > "$OUT" 2>&1
}

calls() { cat "$STATE_DIR/calls.log" 2>/dev/null || true; }
output() { cat "$OUT"; }
contains() { printf '%s\n' "$1" | grep -qF -- "$2"; }

diagnose() {
  echo "  output:"
  sed 's/^/    /' "$OUT"
  echo "  calls:"
  calls | sed 's/^/    /'
}

make_pub_key() {
  local path="$STATE_DIR/cosign.pub"
  printf '%s\n' '-----BEGIN PUBLIC KEY-----' 'STUB' '-----END PUBLIC KEY-----' > "$path"
  printf '%s' "$path"
}

test_policy_manifests() {
  python - <<'PY'
import json, yaml

policy = yaml.safe_load(open('platform/delivery/supply-chain/kyverno-policy.yaml', encoding='utf-8'))
assert policy['apiVersion'] == 'kyverno.io/v1'
assert policy['kind'] == 'ClusterPolicy'
assert policy['metadata']['name'] == 'verify-micro-demo-images'
spec = policy['spec']
assert spec['validationFailureAction'] == 'Enforce'
assert spec['background'] is False
assert spec['failurePolicy'] == 'Fail'
rule = spec['rules'][0]
assert rule['match']['any'][0]['resources']['kinds'] == ['Pod']
vi = rule['verifyImages'][0]
assert set(vi['imageReferences']) == {
    'localhost:5001/micro-demo/*',
    'ghcr.io/*/micro-demo/*',
}, vi['imageReferences']
assert vi['failureAction'] == 'Enforce'
assert vi['required'] is True
assert vi['mutateDigest'] is True
assert vi['verifyDigest'] is True
key = vi['attestors'][0]['entries'][0]['keys']
assert key['publicKeys'] == 'k8s://kyverno/cosign-pub'
assert key['rekor']['ignoreTlog'] is True
assert vi['imageRegistryCredentials']['allowInsecureRegistry'] is True

config = json.load(open('platform/delivery/supply-chain/cosign-offline-signing-config.json', encoding='utf-8'))
assert config['rekorTlogConfig'] == {}
assert config['tsaConfig'] == {}
assert 'rekorTlogUrls' not in config and 'tsaUrls' not in config

assert yaml.safe_load(open('platform/delivery/supply-chain/namespace.yaml', encoding='utf-8'))['metadata']['name'] == 'supply-chain'

ignore = open('platform/delivery/supply-chain/keys/.gitignore', encoding='utf-8').read()
assert '*' in ignore and '!.gitignore' in ignore

ci = open('platform/delivery/supply-chain/ci-supply-chain.yml', encoding='utf-8').read()
for needle in [
    'supply-chain-gate.sh', 'COSIGN_PRIVATE_KEY', 'COSIGN_PASSWORD',
    'actions/upload-artifact@v4', 'TRIVY_SEVERITY: CRITICAL,HIGH',
    'needs: [services, frontend]', 'cosign-installer', 'syft',
]:
    assert needle in ci, needle

docs = open('docs/delivery-supply-chain.md', encoding='utf-8').read()
for needle in [
    'CRITICAL', 'HIGH', 'cosign download sbom', 'cosign-keygen.sh',
    'cosign-sign.sh', 'cosign-verify.sh', 'kyverno-install.sh',
    'kyverno-verify.sh', 'supply-chain-demo.sh', 'COSIGN_PRIVATE_KEY',
    'ci-supply-chain.yml', 'cosign-offline-signing-config.json',
]:
    assert needle in docs, needle
PY
}

test_cosign_keygen() {
  new_case
  local rel="platform/delivery/supply-chain/keys/test-$$"
  CLEANUP_PATHS+=("$ROOT/$rel")
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY_DIR="$rel" \
    bash "$ROOT/scripts/cosign-keygen.sh" > "$OUT" 2>&1
  local status=$?
  if [ "$status" -ne 0 ] || [ ! -f "$ROOT/$rel/cosign.key" ] || [ ! -f "$ROOT/$rel/cosign.pub" ] \
    || ! contains "$(calls)" "cosign generate-key-pair --output-key-prefix ${rel}/cosign"; then
    diagnose; return 1
  fi
  # second run is idempotent
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY_DIR="$rel" \
    bash "$ROOT/scripts/cosign-keygen.sh" > "$OUT" 2>&1
  status=$?
  if [ "$status" -ne 0 ] || ! contains "$(output)" "already exists"; then diagnose; return 1; fi
  # --force regenerates
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY_DIR="$rel" \
    bash "$ROOT/scripts/cosign-keygen.sh" --force > "$OUT" 2>&1
  status=$?
  local gens
  gens="$(calls | grep -c 'cosign generate-key-pair')"
  if [ "$status" -ne 0 ] || [ "$gens" -ne 2 ]; then diagnose; return 1; fi
  # missing password fails clearly
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_KEY_DIR="$rel" bash "$ROOT/scripts/cosign-keygen.sh" > "$OUT" 2>&1
  status=$?
  if [ "$status" -eq 0 ] || ! contains "$(output)" "COSIGN_PASSWORD"; then diagnose; return 1; fi
  return 0
}

test_cosign_sign_and_verify() {
  new_case
  local rel="platform/delivery/supply-chain/keys/test-sign-$$"
  CLEANUP_PATHS+=("$ROOT/$rel")
  mkdir -p "$ROOT/$rel"
  echo "PRIVATE" > "$ROOT/$rel/cosign.key"
  echo "PUBLIC" > "$ROOT/$rel/cosign.pub"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY="$rel/cosign.key" \
    bash "$ROOT/scripts/cosign-sign.sh" \
      localhost:5001/micro-demo/catalog:v1 ghcr.io/acme/micro-demo/catalog:sha > "$OUT" 2>&1
  local status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(calls)" "cosign sign --yes --key $rel/cosign.key --signing-config platform/delivery/supply-chain/cosign-offline-signing-config.json --registry-referrers-mode=legacy --allow-http-registry --allow-insecure-registry localhost:5001/micro-demo/catalog:v1" \
    || ! contains "$(calls)" "cosign sign --yes --key $rel/cosign.key --signing-config platform/delivery/supply-chain/cosign-offline-signing-config.json --registry-referrers-mode=legacy ghcr.io/acme/micro-demo/catalog:sha"; then
    diagnose; return 1
  fi

  # CI env:// key path
  new_case
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY=env://COSIGN_PRIVATE_KEY \
    bash "$ROOT/scripts/cosign-sign.sh" ghcr.io/acme/micro-demo/catalog:sha > "$OUT" 2>&1
  status=$?
  if [ "$status" -ne 0 ] || ! contains "$(calls)" "--key env://COSIGN_PRIVATE_KEY"; then
    diagnose; return 1
  fi

  # missing password and missing key fail
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_KEY="$rel/cosign.key" bash "$ROOT/scripts/cosign-sign.sh" ghcr.io/acme/micro-demo/catalog:sha > "$OUT" 2>&1
  status=$?
  if [ "$status" -eq 0 ] || ! contains "$(output)" "COSIGN_PASSWORD"; then diagnose; return 1; fi
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY="$rel/missing.key" \
    bash "$ROOT/scripts/cosign-sign.sh" ghcr.io/acme/micro-demo/catalog:sha > "$OUT" 2>&1
  status=$?
  if [ "$status" -eq 0 ] || ! contains "$(output)" "key not found"; then diagnose; return 1; fi

  # verify local + remote
  new_case
  echo "PUBLIC" > "$STATE_DIR/cosign.pub"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PUB_KEY="$STATE_DIR/cosign.pub" \
    bash "$ROOT/scripts/cosign-verify.sh" localhost:5001/micro-demo/catalog:v1 ghcr.io/acme/micro-demo/catalog:sha > "$OUT" 2>&1
  status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(calls)" "cosign verify --key $STATE_DIR/cosign.pub --rekor-threshold=0 --allow-http-registry --allow-insecure-registry localhost:5001/micro-demo/catalog:v1" \
    || ! contains "$(calls)" "cosign verify --key $STATE_DIR/cosign.pub --rekor-threshold=0 ghcr.io/acme/micro-demo/catalog:sha"; then
    diagnose; return 1
  fi
  return 0
}

test_scan_and_sbom_publish() {
  new_case
  local outdir="$STATE_DIR/out"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    SUPPLY_CHAIN_OUT_DIR="$outdir" \
    bash "$ROOT/scripts/supply-chain-scan.sh" --publish-sbom localhost:5001/micro-demo/catalog:v1 \
    > "$OUT" 2>&1
  local status=$?
  local slot="localhost_5001_micro-demo_catalog_v1"
  if [ "$status" -ne 0 ] \
    || [ ! -d "$outdir" ] \
    || ! contains "$(calls)" "syft localhost:5001/micro-demo/catalog:v1 -q -o cyclonedx-json=${outdir}/sbom-${slot}.cdx.json -o spdx-json=${outdir}/sbom-${slot}.spdx.json" \
    || ! contains "$(calls)" "syft-insecure-http" \
    || ! contains "$(calls)" "trivy image --severity CRITICAL,HIGH --exit-code 1 --format json --output ${outdir}/trivy-${slot}.json --ignore-unfixed --insecure localhost:5001/micro-demo/catalog:v1" \
    || ! contains "$(calls)" "cosign attach sbom --sbom ${outdir}/sbom-${slot}.cdx.json --type cyclonedx --registry-referrers-mode=legacy --allow-http-registry --allow-insecure-registry localhost:5001/micro-demo/catalog:v1"; then
    diagnose; return 1
  fi

  # Trivy threshold failure is propagated and stops before SBOM publish
  new_case
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    STUB_TRIVY_FAIL=1 SUPPLY_CHAIN_OUT_DIR="$STATE_DIR/out" \
    bash "$ROOT/scripts/supply-chain-scan.sh" --publish-sbom localhost:5001/micro-demo/catalog:v1 > "$OUT" 2>&1
  status=$?
  if [ "$status" -eq 0 ] || contains "$(calls)" "cosign attach"; then
    diagnose; return 1
  fi

  # --no-fail turns the threshold off
  new_case
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    STUB_TRIVY_FAIL=1 SUPPLY_CHAIN_OUT_DIR="$STATE_DIR/out" \
    bash "$ROOT/scripts/supply-chain-scan.sh" --no-fail localhost:5001/micro-demo/catalog:v1 > "$OUT" 2>&1
  status=$?
  if [ "$status" -ne 0 ] || ! contains "$(calls)" "--exit-code 0"; then
    diagnose; return 1
  fi

  # remote image has no insecure flags
  new_case
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    SUPPLY_CHAIN_OUT_DIR="$STATE_DIR/out" \
    bash "$ROOT/scripts/supply-chain-scan.sh" ghcr.io/acme/micro-demo/catalog:sha > "$OUT" 2>&1
  status=$?
  if [ "$status" -ne 0 ] || contains "$(calls)" "--insecure" || contains "$(calls)" "--allow-http-registry"; then
    diagnose; return 1
  fi
  return 0
}

test_gate_ordering() {
  new_case
  mkdir -p "$STATE_DIR/keys"
  echo PRIVATE > "$STATE_DIR/keys/cosign.key"
  echo PUBLIC > "$STATE_DIR/keys/cosign.pub"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY="$STATE_DIR/keys/cosign.key" \
    COSIGN_PUB_KEY="$STATE_DIR/keys/cosign.pub" SUPPLY_CHAIN_OUT_DIR="$STATE_DIR/out" \
    bash "$ROOT/scripts/supply-chain-gate.sh" localhost:5001/micro-demo/catalog:v1 > "$OUT" 2>&1
  local status=$?
  if [ "$status" -ne 0 ]; then diagnose; return 1; fi
  local order
  order="$(calls | grep -E '^(syft |trivy |cosign (attach sbom|sign|verify) )' | sed -E 's/^(syft|trivy|cosign (attach sbom|sign|verify)).*/\1/' | tr '\n' ' ')"
  if [ "$order" != "syft trivy cosign attach sbom cosign sign cosign verify " ]; then
    echo "  unexpected gate order: $order"
    diagnose
    return 1
  fi

  new_case
  mkdir -p "$STATE_DIR/keys"
  echo PRIVATE > "$STATE_DIR/keys/cosign.key"
  echo PUBLIC > "$STATE_DIR/keys/cosign.pub"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY="$STATE_DIR/keys/cosign.key" \
    SUPPLY_CHAIN_OUT_DIR="$STATE_DIR/out" \
    bash "$ROOT/scripts/supply-chain-gate.sh" --scan-only localhost:5001/micro-demo/catalog:v1 > "$OUT" 2>&1
  status=$?
  if [ "$status" -ne 0 ] || contains "$(calls)" "cosign sign" || contains "$(calls)" "cosign verify"; then
    diagnose; return 1
  fi
  return 0
}

test_kyverno_install() {
  new_case
  local pub_dir; pub_dir="$(make_temp_dir)"
  local pub="$pub_dir/cosign.pub"
  printf '%s\n' '-----BEGIN PUBLIC KEY-----' 'STUB' '-----END PUBLIC KEY-----' > "$pub"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/kyverno-install.sh" --pub-key "$pub" > "$OUT" 2>&1
  local status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(output)" "installing Kyverno v1.20.0" \
    || ! contains "$(calls)" "kubectl apply --server-side --force-conflicts -f https://github.com/kyverno/kyverno/releases/download/v1.20.0/install.yaml" \
    || ! contains "$(calls)" "kubectl -n kyverno rollout status deployment/kyverno-admission-controller" \
    || ! contains "$(calls)" "kubectl -n kyverno create secret generic cosign-pub --from-file=cosign.pub=$pub --dry-run=client -o yaml" \
    || ! contains "$(calls)" "kubectl apply -f platform/delivery/supply-chain/kyverno-policy.yaml" \
    || ! contains "$(calls)" "kubectl wait --for=condition=Ready clusterpolicy/verify-micro-demo-images" \
    || [ ! -f "$STATE_DIR/policy" ]; then
    diagnose; return 1
  fi

  # idempotent when Kyverno is already installed and policy already exists
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/kyverno-install.sh" --pub-key "$pub" > "$OUT" 2>&1
  status=$?
  if [ "$status" -ne 0 ] || ! contains "$(output)" "already installed"; then
    diagnose; return 1
  fi
  local applies
  applies="$(calls | grep -c 'apply --server-side')"
  if [ "$applies" -ne 1 ]; then echo "  expected one server-side apply, got $applies"; diagnose; return 1; fi

  # missing public key fails
  new_case
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/kyverno-install.sh" --pub-key "$STATE_DIR/nope.pub" > "$OUT" 2>&1
  status=$?
  if [ "$status" -eq 0 ] || ! contains "$(output)" "public key not found"; then diagnose; return 1; fi
  return 0
}

test_kyverno_admission_check() {
  new_case
  touch "$STATE_DIR/policy" "$STATE_DIR/ns"
  run_script kyverno-verify.sh
  local status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(output)" "PASS: signed image admitted" \
    || ! contains "$(output)" "PASS: unsigned image rejected" \
    || ! contains "$(calls)" "kubectl -n supply-chain run signed-check-" \
    || ! contains "$(calls)" "signed-demo:latest" \
    || ! contains "$(calls)" "kubectl -n supply-chain run unsigned-check-" \
    || ! contains "$(calls)" "unsigned-demo:latest"; then
    diagnose; return 1
  fi

  # unsigned admitted -> test fails
  new_case
  touch "$STATE_DIR/policy" "$STATE_DIR/ns"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" STUB_ADMIT_UNSIGNED=1 \
    bash "$ROOT/scripts/kyverno-verify.sh" > "$OUT" 2>&1
  status=$?
  if [ "$status" -eq 0 ] || ! contains "$(output)" "was admitted"; then diagnose; return 1; fi

  # signed rejected -> test fails
  new_case
  touch "$STATE_DIR/policy" "$STATE_DIR/ns"
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" STUB_REJECT_SIGNED=1 \
    bash "$ROOT/scripts/kyverno-verify.sh" > "$OUT" 2>&1
  status=$?
  if [ "$status" -eq 0 ] || ! contains "$(output)" "signed image was rejected"; then diagnose; return 1; fi

  # missing policy -> clear failure
  new_case
  run_script kyverno-verify.sh
  status=$?
  if [ "$status" -eq 0 ] || ! contains "$(output)" "ClusterPolicy verify-micro-demo-images not found"; then diagnose; return 1; fi
  return 0
}

test_demo_end_to_end_stub() {
  new_case
  local rel="platform/delivery/supply-chain/keys/test-demo-$$"
  CLEANUP_PATHS+=("$ROOT/$rel")
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    COSIGN_PASSWORD=testpass COSIGN_KEY_DIR="$rel" \
    bash "$ROOT/scripts/supply-chain-demo.sh" > "$OUT" 2>&1
  local status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(output)" "building signed-demo and unsigned-demo images" \
    || ! contains "$(output)" "signed image admitted, unsigned image rejected" \
    || ! contains "$(calls)" "podman build -q -t localhost:5001/micro-demo/signed-demo:latest -t localhost:5001/micro-demo/unsigned-demo:latest" \
    || ! contains "$(calls)" "cosign sign --yes --key ${rel}/cosign.key" \
    || ! contains "$(calls)" "cosign verify --key ${rel}/cosign.pub" \
    || ! contains "$(calls)" "kubectl apply --server-side --force-conflicts -f https://github.com/kyverno/kyverno/releases/download/" \
    || ! contains "$(calls)" "kubectl -n supply-chain run unsigned-check-" \
    || ! contains "$(calls)" "unsigned-demo:latest"; then
    diagnose; return 1
  fi
  return 0
}

test_scripts_syntax_and_docs() {
  local f
  for f in scripts/supply-chain-scan.sh scripts/supply-chain-gate.sh scripts/cosign-keygen.sh \
    scripts/cosign-sign.sh scripts/cosign-verify.sh scripts/kyverno-install.sh \
    scripts/kyverno-verify.sh scripts/supply-chain-demo.sh; do
    bash -n "$f" || return 1
    [ -x "$f" ] || { echo "  $f is not executable"; return 1; }
  done
  return 0
}

PASS=0
FAIL=0
run_test_case() {
  local name="$1" test_fn="$2"
  if "$test_fn"; then
    echo "PASS: $name"
    PASS=$((PASS + 1))
  else
    echo "FAIL: $name"
    FAIL=$((FAIL + 1))
  fi
}

run_test_case "Kyverno verifyImages policy, offline signing config, CI snippet and docs assert supply-chain contract" test_policy_manifests
run_test_case "cosign-keygen creates git-ignored key pair, is idempotent and supports --force" test_cosign_keygen
run_test_case "cosign-sign/cosign-verify use key, offline config, env:// key and local registry flags" test_cosign_sign_and_verify
run_test_case "supply-chain-scan runs syft+trivy, enforces threshold and attaches SBOM" test_scan_and_sbom_publish
run_test_case "supply-chain-gate orders scan -> SBOM -> sign -> verify" test_gate_ordering
run_test_case "kyverno-install installs, syncs public key Secret and applies the policy" test_kyverno_install
run_test_case "kyverno-verify proves signed admitted and unsigned rejected" test_kyverno_admission_check
run_test_case "supply-chain-demo runs build, sign, Kyverno install and admission proof" test_demo_end_to_end_stub
run_test_case "supply-chain scripts are executable and pass bash syntax check" test_scripts_syntax_and_docs

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
