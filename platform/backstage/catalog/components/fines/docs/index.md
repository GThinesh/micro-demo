# Fines Service

Overdue fine accrual, payment recording and delinquency threshold.

## Ownership and lifecycle

- **Owner:** `library-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- OpenAPI 3.1: http://localhost:8000/api/fines/v3/api-docs
- Readiness: http://localhost:8000/api/fines/actuator/health/readiness
- Fines API: http://localhost:8000/api/fines/me

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=fines
- ArgoCD application: http://localhost:8080/applications/fines

## Running and verifying locally

Use `make test-fines` and `make deploy`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
