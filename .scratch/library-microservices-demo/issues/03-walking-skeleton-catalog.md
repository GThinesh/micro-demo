# 03: Walking skeleton: Catalog + Postgres + SPA via Kong

**What to build:** The first full vertical slice of the library domain: a Book (with Copies) can be created and a visitor can browse the catalog in a browser through Kong. Establishes the reference patterns every later service copies.

**Blocked by:** 02 Cluster, local registry & Kong edge (`make up`)

**Status:** ready-for-agent

- [ ] Catalog service (Spring Boot 4.2.1, Java 25, Maven module) models Book and Copy separately and exposes REST endpoints to list, create, and edit them, with OpenAPI 3.1 documentation published
- [ ] PostgreSQL holds a dedicated database and role for Catalog; versioned schema migrations run at deploy; sample Books/Copies are seeded
- [ ] React + Vite + TypeScript SPA is served in-cluster behind Kong and shows a catalog browse screen and a Book detail view with copy availability
- [ ] A Book created via API is visible in the SPA after refresh
- [ ] Unit tests, Testcontainers integration tests, and a Playwright "browse catalog" journey pass
- [ ] `make deploy` rolls the slice into the dev namespace and is repeatable
