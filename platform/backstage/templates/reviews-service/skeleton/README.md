# ${{ values.serviceName }}

${{ values.description }}

Scaffolded with the Backstage golden-path template (`reviews-service-template`) for the library microservices showcase.

## Layout

| Path | Purpose |
|---|---|
| `src/main/java/com/microdemo/reviews` | Spring Boot 4 / Java 25 service skeleton |
| `src/test/java/com/microdemo/reviews` | Unit and MockMvc tests with JaCoCo >= 80% gate |
| `Dockerfile` | Temurin 25 JRE image, `-XX:MaxRAMPercentage=70` |
| `.github/workflows/ci.yml` | Build, test, Trivy scan, Syft SBOM, cosign signing, GHCR push |
| `k8s/base`, `k8s/overlays` | Memory-capped Deployment, Service, STRICT PeerAuthentication + dev/staging/prod overlays |
| `gitops/application.yaml` | ArgoCD Application syncing `k8s/overlays/${{ values.namespace }}` into namespace `${{ values.namespace }}` |
| `catalog-info.yaml` | Backstage Component with owner, lifecycle, system, TechDocs/Grafana/ArgoCD links |
| `mkdocs.yml`, `docs/` | TechDocs skeleton (techdocs-core) |
| `observability/dashboard.json` | Grafana RED dashboard starter |

## Build and test

```bash
mvn -B test
mvn -B package
```

## Deploy

1. Push the repository; the CI workflow builds/scans/signs the image at `${{ values.imageRepository }}`.
2. Apply `gitops/application.yaml` in ArgoCD (namespace `${{ values.namespace }}`).
3. Verify the Service is enrolled in the ambient mesh (`istio.io/dataplane-mode: ambient` namespace, STRICT PeerAuthentication).
4. Confirm the Component appears in Backstage with TechDocs rendered from `docs/index.md`.
