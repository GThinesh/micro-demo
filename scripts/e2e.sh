#!/usr/bin/env bash
# Runs the Playwright E2E journeys against the deployed platform on the host.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

pnpm --dir frontend exec playwright test "$@"
