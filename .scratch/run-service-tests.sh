#!/usr/bin/env bash
set -uo pipefail
cd /mnt/e/northern-radar/micro-demo
rc=0
for suite in catalog search circulation fines; do
  echo "=== running $suite ==="
  if bash "scripts/test-${suite}.sh" > ".scratch/test-${suite}.log" 2>&1; then
    echo "=== $suite PASS ==="
  else
    echo "=== $suite FAIL ==="
    rc=1
  fi
  grep -E "Tests run:|BUILD (SUCCESS|FAILURE)|coverage checks" ".scratch/test-${suite}.log" | tail -5
done
exit $rc
