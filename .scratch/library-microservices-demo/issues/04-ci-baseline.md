# 04: CI baseline: build, test gates, image to GHCR

**What to build:** A GitHub Actions pipeline that turns every push and pull request into verified, pullable artifacts, so quality gates are automatic for all modules added later.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** ready-for-agent

- [ ] PR workflow runs the Maven build across all modules, unit tests, and integration tests (using service containers or Testcontainers)
- [ ] JaCoCo coverage gate of at least 80% per service module fails the build when missed
- [ ] Container images build reproducibly and are pushed to GHCR on main; the pushed image is pullable and tagged with the commit SHA
- [ ] Pipeline shape is reusable so new service modules are picked up without duplicating workflow definitions
- [ ] A deliberately broken test or coverage drop on a PR fails the check (verified once)
