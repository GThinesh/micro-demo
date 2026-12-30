#!/usr/bin/env bash
# Builds the catalog, search, members, circulation, fines and notifications service jars and the frontend bundle on the host.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if ! java -version 2>&1 | grep -q 'version "25'; then
  echo "build: Temurin JDK 25 must be on PATH (check JAVA_HOME)" >&2
  java -version 2>&1 | head -1 >&2 || true
  exit 1
fi

echo "build: packaging catalog, search, members, circulation, fines, notifications and bff services"
mvn -q -B -f services/pom.xml -pl catalog,search,members,circulation,fines,notifications,bff -am -DskipTests -Dmaven.test.skip=true package

echo "build: building frontend"
pnpm --dir frontend install --frozen-lockfile
pnpm --dir frontend build
