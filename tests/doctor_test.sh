#!/usr/bin/env bash
# Behavior tests for scripts/doctor.sh at its CLI seam.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DOCTOR="$ROOT/scripts/doctor.sh"

TEMP_DIRS=()
cleanup() {
  local dir
  for dir in "${TEMP_DIRS[@]:-}"; do
    [ -n "$dir" ] && rm -rf "$dir"
  done
}
trap cleanup EXIT

make_temp() {
  local path
  path="$(mktemp)"
  TEMP_DIRS+=("$path")
  printf '%s' "$path"
}

write_stub() {
  local dir="$1" tool="$2" body="$3"
  printf '#!/bin/sh\n%s\n' "$body" > "$dir/$tool"
  chmod +x "$dir/$tool"
}

write_simple_stub() {
  local dir="$1" tool="$2" line="$3"
  printf '#!/bin/sh\nprintf "%%s\\n" %q\n' "$line" > "$dir/$tool"
  chmod +x "$dir/$tool"
}

write_java_stub() {
  local dir="$1" version_line="$2" runtime_line="$3"
  printf '#!/bin/sh\nprintf "%%s\\n" %q %q >&2\n' "$version_line" "$runtime_line" > "$dir/java"
  chmod +x "$dir/java"
}

install_all_stubs() {
  local dir
  dir="$(mktemp -d)"
  TEMP_DIRS+=("$dir")
  write_java_stub "$dir" \
    'openjdk version "25.0.5.1" 2026-11-17 LTS' \
    'OpenJDK Runtime Environment Temurin-25.0.5.1+2 (build 25.0.5.1+2-LTS)'
  write_simple_stub "$dir" kubectl 'Client Version: v1.38.0'
  write_simple_stub "$dir" helm 'v4.3.3+gcd79a89'
  write_simple_stub "$dir" kind 'kind version 0.33.0'
  write_simple_stub "$dir" istioctl 'client version: 1.32.2'
  write_simple_stub "$dir" argocd 'argocd: v3.6.7+803c55c'
  write_simple_stub "$dir" k6 'k6.exe v2.4.0 (commit/dd9395906d)'
  write_simple_stub "$dir" sops 'sops 3.13.3 (latest)'
  write_simple_stub "$dir" age 'v1.4.0'
  write_simple_stub "$dir" cosign 'GitVersion:    v3.1.7'
  write_simple_stub "$dir" syft 'Version:       1.58.0'
  write_simple_stub "$dir" trivy 'Version: 0.77.0'
  printf '%s' "$dir"
}

# Runs doctor with only the stub dir plus POSIX tools on PATH.
# Output lands in OUT_FILE; returns doctor's exit status.
run_doctor() {
  local stub_dir="$1" out_file="$2"
  PATH="$stub_dir:/usr/bin:/bin" bash "$DOCTOR" > "$out_file" 2>&1
}

contains() {
  local haystack="$1" needle="$2"
  printf '%s\n' "$haystack" | grep -qF -- "$needle"
}

contains_i() {
  local haystack="$1" needle="$2"
  printf '%s\n' "$haystack" | grep -qi -- "$needle"
}

diagnose() {
  local out_file="$1"
  echo "  last doctor output:"
  sed 's/^/    /' "$out_file"
}

test_all_tools_present() {
  local dir out status output
  dir="$(install_all_stubs)"
  out="$(make_temp)"
  run_doctor "$dir" "$out"
  status=$?
  output="$(cat "$out")"
  if [ "$status" -eq 0 ] \
    && contains "$output" "java" \
    && contains "$output" "25.0.5.1" \
    && contains "$output" "kubectl" \
    && contains "$output" "v1.38.0" \
    && contains "$output" "cosign" \
    && contains "$output" "v3.1.7" \
    && contains "$output" "trivy" \
    && contains "$output" "0.77.0"; then
    return 0
  fi
  diagnose "$out"
  return 1
}

test_missing_tool_fails() {
  local dir out status output
  dir="$(install_all_stubs)"
  rm "$dir/trivy"
  out="$(make_temp)"
  run_doctor "$dir" "$out"
  status=$?
  output="$(cat "$out")"
  if [ "$status" -ne 0 ] \
    && contains_i "$output" "trivy" \
    && contains_i "$output" "missing" \
    && contains "$output" "kubectl"; then
    return 0
  fi
  diagnose "$out"
  return 1
}

test_wrong_java_major_fails() {
  local dir out status output
  dir="$(install_all_stubs)"
  write_java_stub "$dir" \
    'openjdk version "21.0.5" 2025-10-21 LTS' \
    'OpenJDK Runtime Environment Temurin-21.0.5+11'
  out="$(make_temp)"
  run_doctor "$dir" "$out"
  status=$?
  output="$(cat "$out")"
  if [ "$status" -ne 0 ] && contains "$output" "Temurin JDK 25"; then
    return 0
  fi
  diagnose "$out"
  return 1
}

test_non_temurin_java_25_fails() {
  local dir out status output
  dir="$(install_all_stubs)"
  write_java_stub "$dir" \
    'openjdk version "25.0.5" 2026-11-17 LTS' \
    'OpenJDK Runtime Environment Oracle-25.0.5+11'
  out="$(make_temp)"
  run_doctor "$dir" "$out"
  status=$?
  output="$(cat "$out")"
  if [ "$status" -ne 0 ] && contains "$output" "Temurin JDK 25"; then
    return 0
  fi
  diagnose "$out"
  return 1
}

test_failing_version_command_fails() {
  local dir out status output
  dir="$(install_all_stubs)"
  write_stub "$dir" kubectl 'echo "error: connection refused" >&2; exit 1'
  out="$(make_temp)"
  run_doctor "$dir" "$out"
  status=$?
  output="$(cat "$out")"
  if [ "$status" -ne 0 ] \
    && contains "$output" "kubectl" \
    && contains_i "$output" "error" \
    && ! contains "$output" "ok       kubectl"; then
    return 0
  fi
  diagnose "$out"
  return 1
}

test_empty_version_output_fails() {
  local dir out status output
  dir="$(install_all_stubs)"
  write_stub "$dir" age 'exit 0'
  out="$(make_temp)"
  run_doctor "$dir" "$out"
  status=$?
  output="$(cat "$out")"
  if [ "$status" -ne 0 ] \
    && contains "$output" "age" \
    && contains_i "$output" "no version line"; then
    return 0
  fi
  diagnose "$out"
  return 1
}

if [ ! -f "$DOCTOR" ]; then
  echo "FAIL: scripts/doctor.sh does not exist"
  exit 1
fi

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

run_test_case "all tools present -> exits 0 and prints versions" test_all_tools_present
run_test_case "missing tool -> exits non-zero and names it" test_missing_tool_fails
run_test_case "wrong Java major -> exits non-zero and explains" test_wrong_java_major_fails
run_test_case "non-Temurin Java 25 -> exits non-zero and explains" test_non_temurin_java_25_fails
run_test_case "failing version command -> exits non-zero and reports error" test_failing_version_command_fails
run_test_case "empty version output -> exits non-zero and reports error" test_empty_version_output_fails

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
