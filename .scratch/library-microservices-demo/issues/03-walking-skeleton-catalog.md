# 03: Walking skeleton: Catalog + Postgres + SPA via Kong

**What to build:** The first full vertical slice of the library domain: a Book (with Copies) can be created and a visitor can browse the catalog in a browser through Kong. Establishes the reference patterns every later service copies.

**Blocked by:** 02 Cluster, local registry & Kong edge (`make up`)

**Status:** resolved

- [x] Catalog service (Spring Boot 4.2.1, Java 25, Maven module) models Book and Copy separately and exposes REST endpoints to list, create, and edit them, with OpenAPI 3.1 documentation published
- [x] PostgreSQL holds a dedicated database and role for Catalog; versioned schema migrations run at deploy; sample Books/Copies are seeded
- [x] React + Vite + TypeScript SPA is served in-cluster behind Kong and shows a catalog browse screen and a Book detail view with copy availability
- [x] A Book created via API is visible in the SPA after refresh
- [x] Unit tests, Testcontainers integration tests, and a Playwright "browse catalog" journey pass
- [x] `make deploy` rolls the slice into the dev namespace and is repeatable

## Comments

- 2026-12-29: Implemented Maven module `services/catalog` (Spring Boot 4.2.1 / Java 25, Flyway V1 schema + V2 seed, springdoc OpenAPI 3.1), in-cluster PostgreSQL 16 StatefulSet with `catalog` role/database, React + Vite SPA behind Kong, and `make build`/`deploy`/`test-catalog`/`test-e2e`. Verified: 3 unit + 5 Testcontainers integration tests pass via WSL Podman socket; 2 Playwright journeys pass against `http://localhost:8000`; OpenAPI document reports 3.1.0; repeated `make deploy` succeeds and data persists.
