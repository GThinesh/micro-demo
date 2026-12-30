# Portability: profiles, free-tier cloud swaps and layer toggles

This repo is local-first: everything runs on one Windows laptop with a
single-node kind cluster on local Podman and free/open-source software. The
same manifests are written so the showcase can be moved to free cloud tiers by
swapping configuration instead of rewriting the application, and so the memory
footprint can be tuned to the host by toggling optional layers.

## Profiles (Kustomize overlays)

Profiles live under `platform/portability/`:

| Profile | Path | Layers | Approximate memory |
|---|---|---|---|
| `core` | `platform/portability/profiles/core` | Core platform data plane (Postgres, Redis, Redpanda, Meilisearch, MinIO, Vault, Keycloak, Mailpit, Kong), Istio waypoint, 7 services + SPA | ~2.5–3.5 GiB on the kind node (measured stack in README) |
| `observability` | `platform/portability/profiles/observability` | `core` + OTel Collector, Prometheus, Grafana, Loki, Tempo (`platform/observability`) | adds ~640 MiB full / ~420 MiB lean (`scripts/observability-up.sh --profile lean`) |
| `gitops` | `platform/portability/profiles/gitops` | `core` + gitops layer toggle marker (ArgoCD/environment overlays are installed separately; see below) | ArgoCD ~350 MiB when installed |
| `idp` | `platform/portability/profiles/idp` | `core` + IDP layer toggle marker (Backstage runs as a host Node process, outside the cluster memory cap) | 0 MiB in cluster; ~250–400 MiB on the host |
| `full` | `platform/portability/profiles/full` | `core` + `observability` + `gitops` + `idp` | core + ~1 GiB in-cluster layers + host Backstage |
| `gke` | `platform/portability/cloud/gke` | `core` + GCS swap + Cloud SQL swap + Grafana Cloud swap; GHCR images | smallest cloud footprint (single node, 1 replica each) |

The `gitops` and `idp` profiles render a small `portability-layer-<layer>`
ConfigMap marker into `dev` in addition to the core resources; the actual
ArgoCD installation and the host Backstage process are toggled by their own
scripts (below). The observability layer renders the real lean stack from
`platform/observability`.

### Render and toggle layers

The overlays reuse the canonical manifests at the repository root
(`platform/*.yaml`, `services/*/k8s/*.yaml`, `frontend/k8s/frontend.yaml`), so
there is no second copy to drift. Because those files sit above the overlay
directory, Kustomize runs with `--load-restrictor=LoadRestrictionsNone` (the
same convention `platform/gitops` uses). The helper script adds the flag:

```bash
scripts/portability-profiles.sh list
scripts/portability-profiles.sh render core            # YAML to stdout
scripts/portability-profiles.sh render full --output /tmp/full.yaml
scripts/portability-profiles.sh render gke --tag <git-sha>   # retag GHCR images
scripts/portability-profiles.sh status                  # reads live cluster layers

# Directly with kubectl/kustomize:
kubectl kustomize --load-restrictor=LoadRestrictionsNone platform/portability/profiles/core
```

Apply a rendered profile with `kubectl apply -f -`; do not replace `make
deploy` for the normal local stack (it creates the generated dev Secrets and
initializes databases/Keycloak/Kong config that raw `kubectl apply` does not).
Profiles are for toggling the optional layers and for the cloud overlay:

```bash
# Observability layer (already wired to platform/observability):
scripts/observability-up.sh [--profile full|lean]
scripts/observability-instrument.sh        # OTel env + scrape annotations
scripts/observability-down.sh
scripts/alerts-up.sh                       # Alertmanager + alert rules; Mailpit sink

# GitOps layer (ArgoCD + environment overlays; see platform/gitops and docs/observability.md):
scripts/gitops-up.sh --wait             # install ArgoCD, AppProject and app-of-apps
scripts/gitops-sync.sh status           # dev/staging/prod sync + health
scripts/gitops-drift-proof.sh           # drift OutOfSync -> sync revert -> rollback proof

# IDP layer (host Node process):
scripts/backstage-install.sh
scripts/backstage-up.sh --detach
scripts/backstage-status.sh
```

`scripts/portability-check.sh` renders every profile and the `gke` overlay
offline through Kustomize and asserts the layer markers, service set and cloud
swaps. It needs no cluster (only `kubectl kustomize` or `kustomize` and
`python3` with PyYAML) and is the quickest regression check after manifest
changes:

```bash
scripts/portability-check.sh --verbose
```

## Cloud portability swaps

The GKE overlay under `platform/portability/cloud/gke` composes the core
profile with three reusable Kustomize components from
`platform/portability/cloud/swaps/`:

- `swaps/gcs` — Google Cloud Storage replaces MinIO.
- `swaps/cloudsql` — managed Cloud SQL for PostgreSQL replaces the local
  Postgres StatefulSet, through the Cloud SQL Auth Proxy.
- `swaps/grafana-cloud` — Grafana Cloud free-tier telemetry swap marker; the
  actual second OTel pipeline is the existing, optional deployment at
  `platform/observability/grafana-cloud`.

It also retags the eight showcase images from the local kind registry
(`localhost:5001/micro-demo/<service>:dev`) to GHCR
(`ghcr.io/gthinesh/micro-demo/<service>:latest`) and sets `imagePullPolicy:
IfNotPresent`.

### GKE zonal free-tier overlay

What the overlay renders (verified by `scripts/portability-check.sh`):

- No `StatefulSet/postgres`, no `postgres-init` ConfigMap, no `StatefulSet/minio`
  and no `Service/minio`.
- `Deployment/cloud-sql-proxy` + `ServiceAccount/cloud-sql-proxy` (Workload
  Identity annotation) and a `Service/postgres` re-pointed at the proxy.
- Catalog and Circulation `S3_ENDPOINT=https://storage.googleapis.com`,
  `S3_REGION=auto`, and credentials read from `gcs-hmac-credentials`
  (`ACCESS_ID` / `SECRET`).
- ConfigMaps `portability-gcs-swap`, `portability-cloudsql-swap` and
  `portability-grafana-cloud-swap` documenting the active swaps.
- GHCR images and `IfNotPresent` pull policy for all eight showcase workloads.
- Replicas stay at 1; Kong remains a `NodePort` Service (reach it with a
  firewall rule or `kubectl port-forward -n kong svc/kong-proxy 8000:80`).

Render it with:

```bash
kubectl kustomize --load-restrictor=LoadRestrictionsNone platform/portability/cloud/gke
# or pin CI-built images by SHA:
scripts/portability-profiles.sh render gke --tag <git-sha> --output gke.yaml
```

GKE free-tier notes (verify current quotas/prices before a live demo):

- GKE's free tier waives the cluster management fee for **one zonal Standard
  cluster** per billing account. Autopilot is not needed for this overlay; keep
  the cluster zonal (single zone, e.g. `us-central1-a`) and one small node
  (`e2-small`/`e2-medium`); the always-free Compute Engine `e2-micro` quota
  applies only in `us-west1`, `us-central1` and `us-east1` and is tight for the
  full stack — use the `core` resources in this overlay and skip the
  observability stack if relying on the e2-micro allowance.
- Enable APIs: `container`, `storage`, `sqladmin`, `cloudresourcemanager`,
  `iam`. Create a VPC-native cluster with **Workload Identity** enabled; Cloud
  SQL needs a private IP in the same VPC (or Cloud SQL Auth Proxy with public
  IP + authorized networks; the overlay's proxy uses `--private-ip`).
- Load balancers and static IPs are not covered by the free tier; the overlay's
  Kong Service stays `NodePort` so `kubectl port-forward` works at zero cost.
  Keycloak's `KC_HOSTNAME` (`http://localhost:8000/auth`) and the SPA's OIDC
  redirect URL are set for the local host; update them if you expose Kong on a
  public address, or keep using the port-forward so `localhost:8000` stays
  valid.
- Persistent disks: the remaining StatefulSets (Redpanda, Meilisearch) use small
  PVCs that fall under the free-tier standard disk allowance; everything else is
  stateless or externalized to GCS/Cloud SQL.
- Istio ambient mesh is not required for the cloud swap: the overlay still
  renders `platform/istio.yaml` (waypoint + STRICT PeerAuthentication) and the
  mesh can be installed with `istioctl install --set profile=ambient` if the
  node has headroom.
- Actual GKE deployment automation is intentionally out of scope (see the spec);
  this overlay and the steps below are the documented path.

Deploy steps on GKE (manual, once the placeholders below are replaced):

1. Build/push images through GitHub Actions to
   `ghcr.io/gthinesh/micro-demo/<service>:<sha|latest>` (GHCR is public or
   use an imagePullSecret).
2. Create the managed dependencies:
   - **Cloud SQL for PostgreSQL** (smallest shared-core tier, private IP).
     Replace `PROJECT_ID:REGION:INSTANCE` and the `PROJECT_ID` in the
     `cloud-sql-proxy` ServiceAccount annotation in
     `platform/portability/cloud/swaps/cloudsql/`. Grant the GCP service account
     `roles/cloudsql.client` and bind Workload Identity
     (`gcloud iam service-accounts add-iam-policy-binding ... --member
     serviceAccount:<project>.svc.id.goog[dev/cloud-sql-proxy]`). Create the
     databases/roles `catalog`, `search`, `members`, `circulation`, `fines`,
     `notifications`, `keycloak` with Cloud SQL users (or run the equivalent of
     `platform/postgres.yaml`'s init SQL once).
   - **GCS buckets** `catalog-media` and `audit-anchors` (pre-create them;
     GCS's S3 API does not support CreateBucket). Create a service-account HMAC
     key and a Kubernetes Secret:
     `kubectl -n dev create secret generic gcs-hmac-credentials --from-literal=ACCESS_ID=... --from-literal=SECRET=...`.
3. Create the dev Secrets the app expects (`catalog-db`, `search-db`,
   `members-db`, `circulation-db`, `fines-db`, `notifications-db`,
   `keycloak-db` with `DB_USERNAME`/`DB_PASSWORD`, `vault-dev-root-token`,
   `meilisearch-master-key`, `vault-dev-root-token`, `partner-api`); on the kind
   cluster `deploy.sh` generates these, on GKE create them yourself or adapt the
   same generated-secret helper. Vault dev mode is in-memory as documented; run
   `scripts/seed-vault.sh` after the Vault rollout. Apply the Keycloak realm
   ConfigMap (`kubectl -n dev create configmap keycloak-realm
   --from-file=library-realm.json=platform/keycloak/realm.json`) and render
   Kong's declarative config as `scripts/deploy.sh` does.
4. Apply the rendered overlay:
   `scripts/portability-profiles.sh render gke --tag <sha> | kubectl apply -f -`
   (the Vault seed still expects the port-forwarded/localhost URLs; use
   `kubectl -n dev exec` as the scripts do).

### GCS swap (in place of MinIO)

`swaps/gcs` is a Kustomize Component that deletes the MinIO StatefulSet and
Service and patches Catalog and Circulation. Their application code already
speaks S3; only configuration changes:

| Setting | MinIO (local) | GCS swap |
|---|---|---|
| `S3_ENDPOINT` | `http://minio:9000` | `https://storage.googleapis.com` |
| `S3_REGION` | `us-east-1` | `auto` |
| `S3_ACCESS_KEY` Secret | `minio-credentials/MINIO_ROOT_USER` | `gcs-hmac-credentials/ACCESS_ID` |
| `S3_SECRET_KEY` Secret | `minio-credentials/MINIO_ROOT_PASSWORD` | `gcs-hmac-credentials/SECRET` |
| Buckets | `catalog-media`, `audit-anchors` (auto-created) | same names, pre-created in the GCS project |
| Audit anchors | MinIO `audit-anchors/<date>.json` | identical JSON objects in GCS `audit-anchors` |

Cover images, e-books and daily audit anchors are byte-identical; the GCS free
tier includes 5 GiB-months of standard storage (verify current terms).

### Cloud SQL swap (in place of local PostgreSQL)

`swaps/cloudsql` is a Kustomize Component that removes `StatefulSet/postgres`
and `ConfigMap/postgres-init`, adds the Cloud SQL Auth Proxy (`cloud-sql-proxy`
ServiceAccount + Deployment) and patches `Service/postgres` to select
`app: cloud-sql-proxy`. Every service keeps the same `DB_URL`
(`jdbc:postgresql://postgres:5432/<database>`), DB usernames/passwords and
Flyway migrations. The proxy authenticates with Workload Identity
(`iam.gke.io/gcp-service-account: cloud-sql-proxy@PROJECT_ID.iam.gserviceaccount.com`)
and `--auto-iam-authn`.

The demo's single PostgreSQL instance with one database/role per service is a
resource tradeoff; on Cloud SQL the same logical layout fits the smallest
instance, and one-instance-per-service remains the production posture. Cloud
SQL itself is not a perpetual free tier: use the smallest shared-core instance
with the new-account trial credit, or swap the proxy target to a Cloud SQL
instance in a sandbox project.

### Grafana Cloud free-tier telemetry

The observability layer's local stack (Collector → Tempo/Loki/Prometheus →
Grafana) stays the default. The optional second OTLP pipeline lives at
`platform/observability/grafana-cloud/` (memory-capped 64–128 MiB Collector
Deployment + ConfigMap). It is applied only on top of the observability layer:

```bash
kubectl -n observability create secret generic grafana-cloud-otel \
  --from-literal=GRAFANA_CLOUD_OTLP_ENDPOINT='https://otlp-gateway-<zone>.grafana.net/otlp' \
  --from-literal=GRAFANA_CLOUD_INSTANCE_ID='<instance-id>' \
  --from-literal=GRAFANA_CLOUD_API_TOKEN='<token>'
kubectl apply -k platform/observability/grafana-cloud
```

The Collector sends OTLP traces, metrics and logs to Grafana Cloud with Basic
auth; credentials come only from the `grafana-cloud-otel` Secret
(`GRAFANA_CLOUD_OTLP_ENDPOINT`, `GRAFANA_CLOUD_INSTANCE_ID`,
`GRAFANA_CLOUD_API_TOKEN`), never from Git. Grafana Cloud's free tier includes
limited metrics series, logs and traces per month (check current quotas); use
`memory_limiter`/`batch` (already in the ConfigMap) so the free quota is not
flooded by the local demo. The swap marker ConfigMap
`portability-grafana-cloud-swap` renders into `dev` with the GKE overlay so the
swap is visible even when the observability layer is off.

Other free-tier swaps are documented alternatives, not built: Keycloak can be
replaced by Zitadel or Auth0 free tiers (same OIDC issuer/JWKS config points);
MinIO can also be replaced by any S3-compatible free tier; CI/CD stays on
GitHub Actions with GHCR.

## Verification

`scripts/portability-check.sh` (offline, no cluster) is the acceptance check for
this layer:

- Every profile (`core`, `observability`, `gitops`, `idp`, `full`) and the
  `gke` overlay render valid YAML through Kustomize.
- Layer markers appear only in the intended profile (`core` has none,
  `observability` only observability, `full` all three).
- The GKE overlay removes local Postgres/MinIO, adds the Cloud SQL Auth Proxy
  and re-pointed Service, points Catalog/Circulation at GCS with
  `gcs-hmac-credentials`, retags images to GHCR with `IfNotPresent`, and keeps
  the unchanged JDBC URLs.
- `docs/portability.md`, `docs/tour.md`, `docs/tour-scenarios.md`,
  `GLOSSARY.md` and `docs/adr/` exist and contain the documented vocabulary.

Run it after any manifest or profile change; the behavior tests are in
`tests/portability_test.sh`.
