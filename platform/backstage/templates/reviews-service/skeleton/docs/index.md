# ${{ values.serviceName }} Service

${{ values.description }}

This service was scaffolded from the Backstage golden-path template `reviews-service-template`.

## Ownership

- **Owner:** `${{ values.owner }}`
- **System:** `${{ values.system }}`
- **Lifecycle:** `experimental`

## Endpoints

- Service context path: `/api/${{ values.serviceName }}`
- `GET /api/${{ values.serviceName }}/reviews?bookId=...` — list reviews (public)
- `GET /api/${{ values.serviceName }}/reviews/{id}` — fetch one review (public)
- `POST /api/${{ values.serviceName }}/reviews` — create a review (JWT required)
- `GET /api/${{ values.serviceName }}/actuator/health/readiness` — readiness probe
- `GET /api/${{ values.serviceName }}/v3/api-docs` — OpenAPI 3.1 document

## Run and test locally

```bash
mvn -B test          # unit + MockMvc tests, JaCoCo >= 80% gate
mvn -B package       # build target/${{ values.serviceName }}.jar
```

## Observability

- Micrometer metrics on `/api/${{ values.serviceName }}/actuator/prometheus`
- OpenTelemetry traces exported over OTLP to `otel-collector.observability.svc.cluster.local:4318`
- Structured JSON (ECS) logs on stdout
- Grafana dashboard definition in `observability/dashboard.json`

## Delivery

- CI workflow `.github/workflows/ci.yml`: Maven build/test, Trivy scan, Syft SBOM, cosign signing, GHCR push
- Container image: `${{ values.imageRepository }}`
- GitOps: ArgoCD Application in `gitops/application.yaml` syncing `k8s/overlays/${{ values.namespace }}`
- Mesh enrollment: Istio ambient namespace + STRICT `PeerAuthentication` for this workload
