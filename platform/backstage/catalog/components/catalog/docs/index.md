# Catalog Service

Books, copies, stock, media storage, Redis cache-aside and gRPC inventory API.

## Ownership and lifecycle

- **Owner:** `library-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- OpenAPI 3.1: http://localhost:8000/api/catalog/v3/api-docs
- Readiness: http://localhost:8000/api/catalog/actuator/health/readiness
- Book list: http://localhost:8000/api/catalog/books

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=catalog
- ArgoCD application: http://localhost:8080/applications/catalog

## Running and verifying locally

Use `make test-catalog` and `make deploy`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
