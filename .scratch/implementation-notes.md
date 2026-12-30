# Implementation notes (for agents working tickets)

Repo: `E:/northern-radar/micro-demo`. Tickets: `.scratch/library-microservices-demo/issues/NN-*.md`; spec: `.scratch/library-microservices-demo/spec.md`.

## Environment
- Host is Windows 11 with Git Bash. Run make targets from Git Bash (the Windows toolchain is already on PATH).
- Local platform runs on the Windows host with local Podman (`podman-machine-default` WSL2 machine) + kind cluster `micro-demo` (`KIND_EXPERIMENTAL_PROVIDER=podman`); tools (`podman`, `kind`, `kubectl`, `istioctl`, JDK 25, Maven, pnpm) are on the Windows PATH; Kong on host `http://localhost:8000`. Do not use the WSL Ubuntu distro for platform bring-up or deploys.
- Make targets: `make build` (host: Maven jar + pnpm SPA), `make deploy` (images + manifests + Kong, via `scripts/deploy.sh`), `make test-catalog` (host Maven tests via local Podman API, JaCoCo >= 80% gate), `make test-e2e` (Playwright against localhost:8000), `make smoke`, `make test-platform`, `make test-doctor`.
- Dev secrets are generated on first deploy into Kubernetes Secrets; never commit plaintext credentials except clearly-labelled dev-only demo user passwords in realm-as-code.
- Testcontainers tests run on the Windows host via `make test-*` (the test scripts connect Testcontainers to the local Podman machine).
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
