# 05: Identity: Keycloak realm, SPA PKCE login, JWT validation, role checks

**What to build:** Real sign-in and authorization across the stack: users authenticate through Keycloak from the SPA, Kong validates tokens at the edge, every service independently validates tokens, and roles restrict who can do what.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** resolved

- [x] Keycloak is deployed and seeded from versioned realm-as-code with roles `member`, `librarian`, `admin` and at least one test user per role
- [x] SPA completes OIDC Authorization Code + PKCE login and logout against Keycloak and displays the signed-in user and role
- [x] Requests with no token or an invalid/expired token to protected API routes return 401 at Kong
- [x] Catalog validates JWTs independently against Keycloak keys (defense in depth), returning 401 for bad tokens and 403 when a `member` attempts a librarian write
- [x] Playwright journeys "login as member and view catalog" and "librarian creates a Book" pass

## Comments

- 2026-12-29: Keycloak 26.8.4 deployed to `dev` on the shared Postgres (`keycloak` DB/role, credentials in generated `keycloak-db` Secret) with the `library` realm imported from `platform/keycloak/realm.json` (roles `member`/`librarian`/`admin`, dev-only demo users, public PKCE client `library-spa`) and proxied by Kong under `/auth`. Kong's bundled `jwt` plugin protects catalog write routes; `deploy-wsl.sh` fetches the realm JWKS via the service proxy, extracts the RS256 public key in PEM (`scripts/jwks-public-key.py`), renders `platform/kong.yaml` (`scripts/render-kong-config.py`) and restarts Kong. Catalog is an OAuth2 resource server validating JWTs against the in-cluster JWKS with `realm_access.roles` -> `ROLE_*`; public reads/docs/health stay open and writes require librarian/admin. SPA adds `oidc-client-ts` PKCE login/logout, header user/role display, and a librarian/admin "Add a book" form. Verified: `make test-catalog` (12 tests, JaCoCo >= 80% gate) passes with local JWKS + signed JWTs covering 401 invalid/expired and 403 member writes; `make test-e2e` (4 journeys: browse, member login+logout, librarian creates Book via UI, authenticated API create) passes; `make deploy` run twice exits 0; live curls: no/invalid token -> 401 at Kong, member write -> 403, librarian/admin write -> 201, probe/frontend/catalog GET/docs/health/OIDC discovery -> 200. Existing API-create E2E journey was adapted to obtain a librarian token and send a bearer header because catalog writes are now protected.
