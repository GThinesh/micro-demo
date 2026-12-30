# Backstage Developer Portal

Internal developer portal with Catalog, Scaffolder and TechDocs plugins; runs as a capped host Node process.

## Ownership and lifecycle

- **Owner:** `platform-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- Portal: http://localhost:3000
- Catalog backend API: http://localhost:7007/api/catalog/entities

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=backstage
- ArgoCD application: http://localhost:8080/applications/backstage

## Running and verifying locally

Use `make backstage-up` (host Node process) or `kubectl apply -k platform/backstage/k8s`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
