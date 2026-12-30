# PostgreSQL

Shared PostgreSQL 16 StatefulSet with one database and role per service.

## Ownership and lifecycle

- **Owner:** `platform-team`
- **System:** `library-platform`
- **Kind:** `Resource`
- **Type:** `database`

## Endpoints and links

- In-cluster DSN: postgres.dev.svc.cluster.local:5432

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=postgres
- ArgoCD application: http://localhost:8080/applications/postgres

## Operations notes

Provisioned by the platform manifests under `platform/` and rolled out by `make deploy` or ArgoCD. The local deployment is a documented demo tradeoff (shared single-node instances, memory-capped).
