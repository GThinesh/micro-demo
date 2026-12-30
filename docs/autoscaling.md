# Autoscaling: HPA + k6 load (ticket 26)

This page documents the metrics-server install, HPAs for BFF and Catalog, the
resource request/limit sizing used for HPA percentages, and the k6 load script
that drives traffic through Kong. Tests in `tests/autoscaling_test.sh` validate
the manifests, the k6 script and the scripts with stubbed `kubectl`/`k6`.

## Artifacts

| Path | Purpose |
|---|---|
| `platform/resilience/autoscaling/metrics-server.yaml` | metrics-server v0.7.2 (ServiceAccount, RBAC, Deployment, Service, `v1beta1.metrics.k8s.io` APIService) with `--kubelet-insecure-tls` for kind |
| `platform/resilience/autoscaling/hpa-catalog.yaml` | HPA `autoscaling/v2` for Deployment `catalog` in `dev` (min 2, max 3, CPU 50%, memory 95%) |
| `platform/resilience/autoscaling/hpa-bff.yaml` | HPA `autoscaling/v2` for Deployment `bff` in `dev` (min 2, max 3, CPU 50%, memory 95%) |
| `tests/k6/load.js` | k6 scenarios for BFF home, catalog list/detail, search, borrow/return and cache-busting book creation through Kong |
| `scripts/k6-load.sh` | Wrapper that sets `K6_BASE_URL` (default `http://localhost:8000`) and runs `k6 run tests/k6/load.js` |
| `scripts/autoscaling-install.sh` | Idempotent install: applies metrics-server, patches `catalog`/`bff` resources, applies both HPAs, waits for `kubectl top pods` |
| `scripts/autoscaling-verify.sh` | Verifies metrics-server/APIService Available, `kubectl top pods`, both HPAs' CPU+memory targets, and deployment requests/limits |
| `scripts/autoscaling-demo.sh` | Runs install, starts k6 load, waits for scale-up to >= 3 replicas, waits for k6 to finish, then waits for scale-down to <= 2 |
| `tests/autoscaling_test.sh` | Cluster-free tests: YAML fields, k6 `inspect` (when k6 is present), stubbed script behavior |

## metrics-server

Kind kubelets use self-signed certificates, so the Deployment includes
`--kubelet-insecure-tls`; without it the `metrics.k8s.io` APIService never
becomes Available. `scripts/autoscaling-install.sh` applies the manifest, waits
for `deployment/metrics-server` rollout and
`apiservice/v1beta1.metrics.k8s.io` Available, then polls `kubectl -n dev top
pods` until metrics flow (30 attempts x 2s by default).

The APIService image is `registry.k8s.io/metrics-server/metrics-server:v0.7.2`.
If the single-node cluster cannot pull `registry.k8s.io`, preload or retag the
image and update `platform/resilience/autoscaling/metrics-server.yaml`.

## HPA and resource sizing

Both HPAs target `apps/v1` Deployments in `dev` with:

- `minReplicas: 2`, `maxReplicas: 3` (two replicas also keep a healthy replica
  available for the ticket 25 pod-kill scenario; max 3 fits the 10GB
  single-node kind cluster alongside all other workloads).
- Resource metrics: CPU `averageUtilization: 50`, memory
  `averageUtilization: 95` (CPU drives scaling; memory is a guardrail sized
  above steady-state JVM working set so it does not pin replicas high).
- `behavior.scaleUp`: stabilization 0s, up to +100% or +2 pods per 30s.
- `behavior.scaleDown`: 60s stabilization window, 1 pod per 30s (so scale-down
  is observable within a couple of minutes after k6 stops).

Existing service manifests already had requests/limits, but their memory
requests (256Mi catalog, 192Mi bff) are below actual Spring Boot/JVM
steady-state working sets (read-only cgroup check on the deployed cluster:
catalog ≈506Mi, bff ≈203Mi with `-XX:MaxRAMPercentage=70` on 640Mi/384Mi
limits), so with utilization targets they would always report >100% memory and
never scale down. `scripts/autoscaling-install.sh` therefore patches the live
deployments to:

| Deployment | requests | limits |
|---|---|---|
| `catalog` | cpu `100m`, memory `768Mi` | cpu `1000m`, memory `768Mi` |
| `bff` | cpu `100m`, memory `512Mi` | cpu `1000m`, memory `768Mi` |

Node budget check: the single kind node has 4 CPU / ~10GB allocatable with
~5.9GB memory already requested; after these patches and HPA min 2 the total is
~8.1GB, and 3 replicas of both is ~9.4GB, which still fits.

The repository service manifests were not edited by this worker (ownership
constraint); folding these values into `services/catalog/k8s/catalog.yaml` and
`services/bff/k8s/bff.yaml` is recommended when convenient so a redeploy
without `autoscaling-install.sh` preserves them.

## k6 load script

`tests/k6/load.js` logs in through Keycloak (`library-spa`, password grant)
and creates one fixture book in `setup()`. It then runs these scenarios through
Kong:

| Scenario | Executor | Default rate | Traffic |
|---|---|---|---|
| `bff_home` | constant-arrival-rate | 10/s | authenticated `GET /api/bff/home` (aggregates catalog, circulation, fines, notifications) |
| `catalog_read` | constant-arrival-rate | 4 iterations/s (8 req/s) | `GET /api/catalog/books` + `GET /api/catalog/books/{id}` |
| `search_read` | constant-arrival-rate | 8/s | `GET /api/search/books?q=...` |
| `borrow_return` | constant-vus | 1 VU | `POST /api/circulation/loans` then `POST /api/circulation/loans/{id}/return` with `Idempotency-Key` |
| `catalog_create` | constant-arrival-rate | 1 per 10s | `POST /api/catalog/books` (invalidates the Catalog Redis list cache so list reads hit PostgreSQL) |

Default rates stay under Kong's per-route per-IP limits (`platform/kong.yaml`):
10/s on catalog/search/circulation routes and 20/s on `/api/bff`. Thresholds:
`http_req_failed < 5%`, `http_req_duration p(95) < 5s`. Default hold duration is
`2m`.

Environment tunables: `K6_BASE_URL` (default `http://localhost:8000`),
`K6_HOLD` (default `2m`), `K6_BFF_RATE` (10), `K6_CATALOG_RATE` (4),
`K6_SEARCH_RATE` (8), `K6_CREATE_RATE` (1 per 10s), plus optional
`K6_MEMBER_USER`/`K6_MEMBER_PASSWORD` and
`K6_LIBRARIAN_USER`/`K6_LIBRARIAN_PASSWORD` (defaults `member1`/
`member-demo-pass`, `librarian1`/`librarian-demo-pass`). The borrow/return
scenario requires `member1` to have spare active-loan capacity and no unpaid
fines; if member1 is blocked, return loans or pay fines before the demo.

## Running the demo

```bash
# Install metrics-server + HPAs + resource sizing
bash scripts/autoscaling-install.sh

# Verify metrics-server, HPAs and resources
bash scripts/autoscaling-verify.sh

# Run load only
bash scripts/k6-load.sh

# Full demo: install -> k6 load -> scale up -> settle down
bash scripts/autoscaling-demo.sh

# Cluster-free tests
bash tests/autoscaling_test.sh
```

While the demo runs you can observe:

```bash
kubectl -n dev get hpa bff catalog
kubectl -n dev get hpa bff -w
kubectl -n dev top pods
```

Demo tunables: `K6_HOLD` (2m), `BASELINE_REPLICAS` (2), `TARGET_REPLICAS` (3),
`SCALE_UP_TIMEOUT` (300s), `SCALE_DOWN_TIMEOUT` (300s), `POLL_INTERVAL` (5s).
The script passes if either HPA reaches `TARGET_REPLICAS` while k6 is running
and both settle to `<= BASELINE_REPLICAS` after k6 exits. If live CPU stays
below the 50% target, raise `K6_BFF_RATE` toward the 20/s Kong limit or lower
the target in the HPA manifests.

## Verification performed

- `bash tests/autoscaling_test.sh` → 11 passed, 0 failed. It validates the HPA
  and metrics-server YAML fields, validates `tests/k6/load.js` statically and
  with `k6 inspect`, and exercises `autoscaling-install.sh`,
  `autoscaling-verify.sh`, `k6-load.sh` and `autoscaling-demo.sh` with stub
  `kubectl`/`k6` (success and failure paths including scale-up/scale-down,
  missing metrics, missing resources and k6 exiting early).
- **Not live-verified**: this worker was instructed not to run
  cluster-mutating commands, so metrics-server installation, `kubectl top`, HPA
  scaling and the k6 load run have not been observed against the kind cluster.
  The live check is `bash scripts/autoscaling-demo.sh` followed by
  `bash scripts/autoscaling-verify.sh`.

## Suggested shared-file integration

Add to `Makefile` (and `.PHONY`):

```make
test-autoscaling:
	@bash tests/autoscaling_test.sh

autoscaling-install:
	@bash scripts/autoscaling-install.sh

autoscaling-verify:
	@bash scripts/autoscaling-verify.sh

k6-load:
	@bash scripts/k6-load.sh

autoscaling-demo:
	@bash scripts/autoscaling-demo.sh
```

Optionally list these under Autoscaling in `README.md` and link this page from
`docs/architecture.md`. CI can add a job running
`bash tests/autoscaling_test.sh`; `scripts/deploy.sh` can optionally call
`bash scripts/autoscaling-install.sh` after service rollout (or leave HPA
opt-in via the make target).
