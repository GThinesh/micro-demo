#!/usr/bin/env bash
# Checks the Kong probe route from the Windows host (run from Git Bash).
set -euo pipefail

KONG_HOST_PORT="${KONG_HOST_PORT:-8000}"

body="$(mktemp)"
trap 'rm -f "$body"' EXIT

code="$(curl -fsS -o "$body" -w '%{http_code}' "http://localhost:${KONG_HOST_PORT}/probe")"
echo "host probe: HTTP $code"
[ "$code" = "200" ]
