# 12: Dynamic DB credentials: Vault Database engine + ESO + SOPS/age

**What to build:** Database access moves from static passwords to short-lived credentials issued by Vault and synced into workloads, while bootstrap secrets are stored encrypted in Git with SOPS+age.

**Blocked by:** 11 Members service with Vault Transit PII envelope encryption

**Status:** ready-for-agent

- [ ] Vault's Database secrets engine is configured against PostgreSQL and issues short-lived credentials to the service roles
- [ ] External Secrets Operator syncs the Vault-issued credentials into workload secrets, and services connect to their databases using them
- [ ] No static database password remains in Git manifests or committed configuration; bootstrap secrets (e.g., initial admin credentials) are SOPS+age encrypted and decrypt via a make target
- [ ] Credential rotation or lease expiry is demonstrated and the service stays healthy through refresh (or the re-sync path is proven by test/script)
- [ ] Vault seeding (Transit, Database engine, policies) remains automated and idempotent across restarts
