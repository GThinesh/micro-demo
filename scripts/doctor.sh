#!/usr/bin/env bash
# Verifies the micro-demo toolchain is installed and resolvable on PATH.
set -uo pipefail

REQUIRED_JAVA_MAJOR=25

# name|version command|pattern selecting the version line
TOOL_SPECS=(
  'java|java -version|version "'
  'kubectl|kubectl version --client|^Client Version'
  'helm|helm version --short|^v'
  'kind|kind --version|^kind version'
  'istioctl|istioctl version --remote=false|^client version'
  'argocd|argocd version --client --short|^argocd:'
  'k6|k6 version|^k6'
  'sops|sops --version|^sops'
  'age|age --version|^v'
  'cosign|cosign version|GitVersion'
  'syft|syft version|^Version'
  'trivy|trivy --version|Version:'
)

problems=0
tool_count=0

for spec in "${TOOL_SPECS[@]}"; do
  IFS='|' read -r tool cmd pattern <<< "$spec"
  tool_count=$((tool_count + 1))

  if ! command -v "$tool" >/dev/null 2>&1; then
    printf 'MISSING  %-9s not found on PATH\n' "$tool"
    problems=$((problems + 1))
    continue
  fi

  output="$(bash -c "$cmd" 2>&1)"
  status=$?
  first_line="$(printf '%s\n' "$output" | head -n 1)"
  version="$(printf '%s\n' "$output" | grep -m1 -E -- "$pattern" || true)"

  if [ "$status" -ne 0 ]; then
    printf 'ERROR    %-9s version command exited %d: %s\n' "$tool" "$status" "$first_line"
    problems=$((problems + 1))
    continue
  fi
  if [ -z "$version" ]; then
    printf 'ERROR    %-9s version command produced no version line\n' "$tool"
    problems=$((problems + 1))
    continue
  fi
  if [ "$tool" = java ]; then
    if ! printf '%s\n' "$output" | grep -q "version \"${REQUIRED_JAVA_MAJOR}\." \
      || ! printf '%s\n' "$output" | grep -qi 'temurin'; then
      printf 'WRONG    %-9s %s\n' "$tool" "$version"
      printf 'java: expected Temurin JDK %s on PATH, found: %s\n' "$REQUIRED_JAVA_MAJOR" "$version"
      problems=$((problems + 1))
      continue
    fi
  fi

  printf 'ok       %-9s %s\n' "$tool" "$version"
done

if [ "$problems" -gt 0 ]; then
  printf '\ndoctor: %d problem(s) found\n' "$problems" >&2
  exit 1
fi
printf '\ndoctor: all %d tools ready\n' "$tool_count"
