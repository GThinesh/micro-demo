# Redis

Redis cache-aside store and distributed lock for hold placement.

## Ownership and lifecycle

- **Owner:** `platform-team`
- **System:** `library-platform`
- **Kind:** `Resource`
- **Type:** `cache`

## Endpoints and links

- In-cluster endpoint: redis.dev.svc.cluster.local:6379

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=redis
- ArgoCD application: http://localhost:8080/applications/redis

## Operations notes

Provisioned by the platform manifests under `platform/` and rolled out by `make deploy` or ArgoCD. The local deployment is a documented demo tradeoff (shared single-node instances, memory-capped).
