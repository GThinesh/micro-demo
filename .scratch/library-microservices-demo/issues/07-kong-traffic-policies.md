# 07: Kong traffic policies: rate limiting & partner API key-auth

**What to build:** Edge policies that protect and open the API: public routes are rate-limited, and a separate partner API route is authenticated with API keys and serves catalog reads without a user session.

**Blocked by:** 05 Identity: Keycloak realm, SPA PKCE login, JWT validation, role checks

**Status:** ready-for-agent

- [ ] Rate limiting is configured declaratively on public routes; a burst test yields 429 above the threshold while within-limit requests pass
- [ ] Partner route rejects missing or invalid API keys with 401 and accepts a valid key
- [ ] Partner route serves catalog read data without requiring a user JWT
- [ ] Automated tests cover both behaviors through Kong
