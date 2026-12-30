# ADR-0002: One PostgreSQL instance with one database and role per service

- Status: Accepted
- Date: 2026-12-30

## Context

The spec calls for polyglot persistence and per-service data ownership. The
host's memory budget cannot support seven PostgreSQL instances plus Redpanda,
Meilisearch, Redis, MinIO, Vault, Keycloak, Kong and Istio.

## Decision

Run a single PostgreSQL 16 StatefulSet in `dev`, with a separate database and
login role for each service (`catalog`, `search`, `members`, `circulation`,
`fines`, `notifications`, `keycloak`). Access is granted per service with
generated credentials (short-lived via Vault dynamic credentials on the
roadmap); Flyway owns each service's schema. The cloud swap replaces this
StatefulSet with a managed Cloud SQL instance while keeping the same database
and role layout behind the `postgres` Service name.

## Consequences

- Services stay isolated at the database/role boundary and can be split onto
  separate instances later without code changes (only `DB_URL`).
- One database per service (or instance per service) remains the documented
  production posture; this is a deliberate demo compromise.
- Backups, failover and multi-instance PostgreSQL are out of scope.
