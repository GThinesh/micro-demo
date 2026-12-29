# 11: Members service with Vault Transit PII envelope encryption

**What to build:** The Members bounded context — accounts with lifecycle statuses — whose personal data (email, phone, address) is encrypted at the application layer with envelope encryption whose key-encryption key lives in Vault Transit.

**Blocked by:** 05 Identity: Keycloak realm, SPA PKCE login, JWT validation, role checks

**Status:** ready-for-agent

- [ ] Members service exposes REST endpoints to register, view, update, suspend, and reactivate Members, with statuses `ACTIVE`, `SUSPENDED`, `DELINQUENT`, documented in OpenAPI
- [ ] PII fields (email, phone, address) are stored as ciphertext: per-record data key encrypts with AES-256-GCM, and the data key is wrapped by the Vault Transit key; plaintext never appears in the database
- [ ] Vault dev server is deployed with automated seeding of the Transit key name and policies (re-runnable on restart)
- [ ] Removing or disabling the Transit key makes PII reads fail; restoring/reseeding makes them succeed (proven by test or script)
- [ ] SPA shows the signed-in member's profile and a librarian member-management screen (list, suspend, reactivate)
- [ ] Unit and Testcontainers integration tests pass; Members service emits `members.events` on status changes through its outbox
