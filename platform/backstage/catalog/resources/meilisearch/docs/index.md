# Meilisearch

Meilisearch full-text search index for the search CQRS read model.

## Ownership and lifecycle

- **Owner:** `platform-team`
- **System:** `library-platform`
- **Kind:** `Resource`
- **Type:** `search`

## Endpoints and links

- In-cluster endpoint: meilisearch.dev.svc.cluster.local:7700

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=meilisearch
- ArgoCD application: http://localhost:8080/applications/meilisearch

## Operations notes

Provisioned by the platform manifests under `platform/` and rolled out by `make deploy` or ArgoCD. The local deployment is a documented demo tradeoff (shared single-node instances, memory-capped).
