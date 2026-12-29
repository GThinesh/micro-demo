# 05: Identity: Keycloak realm, SPA PKCE login, JWT validation, role checks

**What to build:** Real sign-in and authorization across the stack: users authenticate through Keycloak from the SPA, Kong validates tokens at the edge, every service independently validates tokens, and roles restrict who can do what.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** ready-for-agent

- [ ] Keycloak is deployed and seeded from versioned realm-as-code with roles `member`, `librarian`, `admin` and at least one test user per role
- [ ] SPA completes OIDC Authorization Code + PKCE login and logout against Keycloak and displays the signed-in user and role
- [ ] Requests with no token or an invalid/expired token to protected API routes return 401 at Kong
- [ ] Catalog validates JWTs independently against Keycloak keys (defense in depth), returning 401 for bad tokens and 403 when a `member` attempts a librarian write
- [ ] Playwright journeys "login as member and view catalog" and "librarian creates a Book" pass
