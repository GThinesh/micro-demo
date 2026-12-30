# Backend-for-Frontend

Backend-for-frontend aggregation and JWT-validating proxy for the SPA.

## Ownership and lifecycle

- **Owner:** `library-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- Home aggregate: http://localhost:8000/api/bff/home
- BFF proxy: http://localhost:8000/api/bff/

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=bff
- ArgoCD application: http://localhost:8080/applications/bff

## Running and verifying locally

Use `make test-contracts` and `make deploy`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
