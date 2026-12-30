# MinIO

S3-compatible object storage for covers, e-books and audit anchors.

## Ownership and lifecycle

- **Owner:** `platform-team`
- **System:** `library-platform`
- **Kind:** `Resource`
- **Type:** `object-storage`

## Endpoints and links

- In-cluster endpoint: http://minio.dev.svc.cluster.local:9000

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=minio
- ArgoCD application: http://localhost:8080/applications/minio

## Operations notes

Provisioned by the platform manifests under `platform/` and rolled out by `make deploy` or ArgoCD. The local deployment is a documented demo tradeoff (shared single-node instances, memory-capped).
