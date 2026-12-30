# Kong API Gateway

DB-less edge gateway: routing, JWT validation, rate limiting and partner API keys.

## Ownership and lifecycle

- **Owner:** `platform-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- Gateway: http://localhost:8000
- Probe route: http://localhost:8000/probe

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=kong
- ArgoCD application: http://localhost:8080/applications/kong

## Running and verifying locally

Use `make up` (platform Kong is rolled out by `make deploy`).

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
