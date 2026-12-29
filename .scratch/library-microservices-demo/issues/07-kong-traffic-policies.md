# 07: Kong traffic policies: rate limiting & partner API key-auth

**What to build:** Edge policies that protect and open the API: public routes are rate-limited, and a separate partner API route is authenticated with API keys and serves catalog reads without a user session.

**Blocked by:** 05 Identity: Keycloak realm, SPA PKCE login, JWT validation, role checks

**Status:** resolved

- [x] Rate limiting is configured declaratively on public routes; a burst test yields 429 above the threshold while within-limit requests pass
- [x] Partner route rejects missing or invalid API keys with 401 and accepts a valid key
- [x] Partner route serves catalog read data without requiring a user JWT
- [x] Automated tests cover both behaviors through Kong

## Comments

- 2026-12-29: Added declarative Kong traffic policies in `platform/kong.yaml`:
  - `rate-limiting` (bundled OSS plugin, `policy: local`, `limit_by: ip`) on `catalog-api-read` and `catalog-api-write` at 10 requests/second and 600 requests/minute per client IP; `/probe` at 20/second and 600/minute so smoke tests stay safe. `/auth` and SPA static assets are intentionally not rate-limited (OIDC login loads multiple Keycloak assets and the SPA loads its bundle, which could break sign-in/UI journeys). Exceeding a window returns 429 with `Retry-After` and `RateLimit-*` / `X-RateLimit-*` headers; the per-second window recovers within 1s while the minute budget keeps repeated test runs from being poisoned.
  - Separate `catalog-partner` service and `partner-catalog-read` route at `/partner/catalog` (`GET`/`HEAD`/`OPTIONS`, `strip_path: true`) pointing at the catalog service `/api/catalog` read API. `key-auth` requires `X-API-Key` or `apikey` (header only, credentials hidden from upstream); consumer `partner-catalog` holds the key and has its own 20/second + 600/minute rate limit (`limit_by: credential`). No user JWT is needed because catalog reads are public upstream.
  - `deploy-wsl.sh` generates the partner API key on first deploy into Secret `dev/partner-api` (`API_KEY`) and passes it to `scripts/render-kong-config.py` as a new optional third argument, which replaces the clearly-labelled `dev-partner-key-placeholder` in the template (kept when the argument is omitted so `make up`'s static `platform/kong.yaml` remains valid before deploy). `scripts/e2e.sh` reads the key from the Secret (or `PARTNER_API_KEY`) and exports it to Playwright.
  - Playwright (`frontend/e2e/catalog.spec.ts`) now covers: missing/invalid partner key -> 401 and valid key -> 200 catalog JSON list without any `Authorization` header; a 60-request burst to `/api/catalog/books` through Kong producing both 200 and 429, followed by a post-window 200.
  - Verified live: `make deploy` twice exits 0 (`configmap/kong-declarative-config unchanged` on the second run); `make test-e2e` passes 7/7 three times (including twice back-to-back without redeploy, confirming no rate-limit poisoning); `make test-catalog` 17 tests, JaCoCo >= 80%; `make test-mesh` all checks pass; `make smoke` probe 200; `make test-platform` 11/11; `make test-doctor` 6/6. Explicit curls through Kong: missing key 401 ("No API key found in request"), invalid key 401 ("Unauthorized"), valid `X-API-Key` 200 with catalog JSON (no JWT), POST to partner route 405, `/probe` 200; burst of 60 requests produced 30x200 and 30x429 (headers `X-RateLimit-Limit-Second: 10`, `RateLimit-Remaining: 0`, `Retry-After: 1`) and a request after 1.3s returned 200. `render-kong-config.py` was checked in 2-arg mode (placeholder retained) and 3-arg mode (key injected).
