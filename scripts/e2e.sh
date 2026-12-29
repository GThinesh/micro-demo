#!/usr/bin/env bash
# Runs the Playwright E2E journeys against the deployed platform on the host.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [ -z "${PARTNER_API_KEY:-}" ]; then
  WSL_DISTRO="${WSL_DISTRO:-Ubuntu}"
  encoded="$(MSYS_NO_PATHCONV=1 wsl.exe -d "$WSL_DISTRO" -- bash -lc \
    'export PATH="$HOME/.local/bin:$PATH"; kubectl -n dev get secret partner-api -o jsonpath="{.data.API_KEY}"' \
    2>/dev/null | tr -d '\r' || true)"
  if [ -n "$encoded" ]; then
    PARTNER_API_KEY="$(printf '%s' "$encoded" | base64 -d)"
  fi
fi
if [ -z "${PARTNER_API_KEY:-}" ]; then
  echo "e2e: partner API key not found; run make deploy or set PARTNER_API_KEY" >&2
  exit 1
fi
export PARTNER_API_KEY

pnpm --dir frontend exec playwright test "$@"
