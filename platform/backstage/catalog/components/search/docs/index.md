# Search Service

CQRS read model over catalog events backed by Meilisearch.

## Ownership and lifecycle

- **Owner:** `library-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- OpenAPI 3.1: http://localhost:8000/api/search/v3/api-docs
- Readiness: http://localhost:8000/api/search/actuator/health/readiness
- Search API: http://localhost:8000/api/search/books?q=clean

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=search
- ArgoCD application: http://localhost:8080/applications/search

## Running and verifying locally

Use `make test-search` and `make deploy`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
