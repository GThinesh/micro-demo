# Implementation notes (for agents working tickets)

Repo: `E:/northern-radar/micro-demo`. Tickets: `.scratch/library-microservices-demo/issues/NN-*.md`; spec: `.scratch/library-microservices-demo/spec.md`.

## Environment
- Host is Windows 11 with Git Bash. Run make targets from Git Bash after:
  `WINPATH=$(powershell -NoProfile -Command "[Environment]::GetEnvironmentVariable('Path','User') + ';' + [Environment]::GetEnvironmentVariable('Path','Machine')" | tr -d '\r'); export PATH="/usr/bin:/mingw64/bin:$(cygpath -p "$WINPATH")"; export JAVA_HOME="C:/Program Files/Eclipse Adoptium/jdk-25.0.5.10002-hotspot"`
- Local platform runs in WSL Ubuntu with Podman (rootless) + kind cluster `micro-demo`; kubectl at `~/.local/bin/kubectl` in WSL; Kong on host `http://localhost:8000`.
- Make targets: `make build` (host: Maven jar + pnpm SPA), `make deploy` (images + manifests + Kong), `make test-catalog` (WSL Maven tests via Podman socket, JaCoCo >= 80% gate), `make test-e2e` (Playwright against localhost:8000), `make smoke`, `make test-platform`, `make test-doctor`.
- Dev secrets are generated on first deploy into Kubernetes Secrets; never commit plaintext credentials except clearly-labelled dev-only demo user passwords in realm-as-code.
- Testcontainers tests run inside WSL via `make test-catalog` (Podman socket configured by the script).
- Services: Spring Boot 4.2.1 / Java 25 / Maven module under `services/` (parent `services/pom.xml`, currently module `catalog`). Note Boot 4 uses Jackson 3 (`tools.jackson.databind.*`) and Testcontainers 2.0 (`org.testcontainers.postgresql.PostgreSQLContainer`, non-generic).
- Frontend: React 19 + Vite + TS + TanStack Query + oidc-client-ts; built on host with pnpm.
- CI: `.github/workflows/ci.yml` — do not edit unless the ticket says so.

## Ways of working
- Implement ticket end-to-end, verify live with `make deploy` (twice for repeatability), `make test-catalog`, `make test-e2e`, and ticket-specific curls/checks.
- Keep `make up`, `make smoke`, `make test-platform`, `make test-doctor` working.
- Do NOT commit, push, reset, or change git history; report back so the orchestrator reviews and commits.
- Do not touch files owned by a parallel worker; avoid changing shared scripts unnecessarily.
- Keep tests at public seams (HTTP API / UI / cluster probes), no implementation-detail assertions.
- Update README and the ticket file (checkboxes + Status + Comments) with what you did and verified.
