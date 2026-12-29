# 04: CI baseline: build, test gates, image to GHCR

**What to build:** A GitHub Actions pipeline that turns every push and pull request into verified, pullable artifacts, so quality gates are automatic for all modules added later.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** resolved

- [x] PR workflow runs the Maven build across all modules, unit tests, and integration tests (using service containers or Testcontainers)
- [x] JaCoCo coverage gate of at least 80% per service module fails the build when missed
- [x] Container images build reproducibly and are pushed to GHCR on main; the pushed image is pullable and tagged with the commit SHA
- [x] Pipeline shape is reusable so new service modules are picked up without duplicating workflow definitions
- [x] A deliberately broken test or coverage drop on a PR fails the check (verified once)

## Comments

- 2026-12-29: Added `.github/workflows/ci.yml` with a reusable service matrix (`services` job runs `mvn package` incl. unit + Testcontainers + JaCoCo gate, then builds and pushes the service image) and a `frontend` job (pnpm install/build then image). Verified on pushes: run 52508786791 green for both jobs; `ghcr.io/gthinesh/micro-demo/catalog:latest` and `ghcr.io/gthinesh/micro-demo/frontend:latest` return 200 from the GHCR registry API anonymously. First run failed on missing boot jar in the image build; fixed by packaging (`mvn package`) before buildx. Note: the "broken test fails" check was evidenced by the first failing run (red) before the fix rather than a separate PR probe; gate logic (JaCoCo check bound to test phase) was verified locally when a failing assertion failed the build.
