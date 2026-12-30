# Progressive delivery: Catalog v2 canary with Argo Rollouts + Istio

Ticket 23 rolls Catalog v2 out as an Argo Rollouts canary with Istio traffic
shifting at **10% -> 50% -> 100%**, samples the version reported by each
response, and proves that an unhealthy canary is aborted automatically back to
v1.

## Artifacts

```
platform/delivery/canary/
  rollout.yaml            # Rollout catalog (same pod spec as services/catalog/k8s/catalog.yaml)
  virtual-service.yaml    # VirtualService catalog-canary: primary route stable/canary + canary-probe route
  destination-rule.yaml   # DestinationRule catalog-canary subsets stable/canary
  analysis-template.yaml  # AnalysisTemplate catalog-canary-health (Job probes canary via ?canary-probe=1)
  kustomization.yaml
scripts/canary-up.sh          # installs Argo Rollouts, builds v1/v2 images, switches dev Catalog to the Rollout
scripts/canary-scenario.sh    # samples traffic mix at 10/50/100 and proves auto-abort revert
```

The Rollout strategy:

- `trafficRouting.istio.virtualService.name: catalog-canary`, route `primary`,
  subsets `stable`/`canary` from DestinationRule `catalog-canary`.
- `steps: setWeight 10 -> pause {} -> setWeight 50 -> pause {} -> setWeight 100`.
- `stableMetadata.labels.version: v1` / `canaryMetadata.labels.version: v2` on
  the pods so Istio waypoint metrics also carry the version.
- `progressDeadlineSeconds: 120`, `progressDeadlineAbort: true` plus background
  analysis `catalog-canary-health` (Job checks
  `GET /api/catalog/actuator/health/readiness?canary-probe=1`; the VirtualService
  `canary-probe` route sends that query directly to the `canary` subset).
  A failed probe (or a canary that never becomes ready) aborts the Rollout,
  which resets the VirtualService canary weight to 0 (100% v1).

## Version reporting

`scripts/canary-up.sh` derives two images from the running catalog image:

```dockerfile
FROM <current catalog image>
ENV MANAGEMENT_INFO_ENV_ENABLED=true
ENV INFO_APP_VERSION=v1   # or v2
```

Spring Boot exposes `info.app.version` on `GET /api/catalog/actuator/info`
(permitted without auth by Catalog's security config), so every response
through the Istio weighted route reports `"version":"v1"` or `"version":"v2"`.
The v2 image is the same catalog build marked as v2; the canary demonstration
is about traffic shifting and version observability, not new business logic.

## Run it

Requires the platform deployed (`make up && make deploy` / `make smoke`) and
Istio ambient mesh with the dev waypoint (`platform/istio.yaml`).

```bash
bash scripts/canary-up.sh
# or full guided scenario (success + failure phases):
bash scripts/canary-scenario.sh
# faster iteration:
CANARY_SAMPLES=50 bash scripts/canary-scenario.sh
```

`canary-scenario.sh`:

1. Calls `canary-up.sh`, which installs Argo Rollouts v1.11.0 if needed, builds
   and pushes `localhost:5001/micro-demo/catalog:v1` and `:v2`, deletes the dev
   `Deployment/catalog` (the `Service/catalog` stays), and applies the Rollout,
   VirtualService, DestinationRule and AnalysisTemplate. On subsequent runs it
   resets any non-v1 rollout to a clean Healthy v1 Rollout.
2. Starts an in-mesh probe Pod in `dev` and issues N (default 100) requests to
   `http://catalog.dev.svc.cluster.local:8080/api/catalog/actuator/info`.
3. Triggers the canary by patching the Rollout template image to `v2`, waits
   for canary weight 10% (VirtualService `primary` route), samples responses
   and asserts v1 and v2 are mixed (~10% v2, tolerance 2-30%), promotes the
   manual pause, repeats at 50% (tolerance 25-75%), promotes again, waits for
   the Rollout to become Healthy on v2 and asserts 100% v2.
4. Failure phase: resets to v1, patches the template to the unhealthy
   `nginx:1.30.9-alpine` image, waits for `status.abort=true` and VirtualService
   canary weight 0, and asserts every sampled response is v1. This is the
   automatic abort path (background AnalysisRun failure and/or
   `progressDeadlineAbort`), not a manual `abort` call.

Promotion uses `kubectl patch rollout catalog --subresource=status` (clearing
`pauseConditions`), the same operation as `kubectl argo rollouts promote`; abort
uses the same `status.abort` patch as `kubectl argo rollouts abort`. Live abort
can also be demonstrated manually:

```bash
bash scripts/canary-scenario.sh --success-only   # or start a canary manually
kubectl -n dev patch rollout catalog --subresource=status --type=merge -p '{"status":{"abort":true}}'
kubectl -n dev get virtualservice catalog-canary -o yaml   # primary canary weight back to 0
```

Useful commands:

```bash
kubectl -n dev get rollout catalog -o wide
kubectl -n dev get virtualservice catalog-canary -o yaml
kubectl -n dev get analysisruns
kubectl -n dev get pods -l app=catalog --show-labels
bash scripts/gitops-sync.sh status dev   # if Argo CD is managing dev, pause auto-sync before running the scenario
```

Note: when Argo CD is installed, `micro-demo-dev` tracks the Deployment-based
overlay. Pause its automated sync (or run the canary before GitOps sync) while
the Rollout replaces the Deployment, otherwise self-heal will try to restore
`Deployment/catalog`. Running `bash scripts/canary-up.sh` again after the
scenario restores a clean v1 Rollout; to return to Deployment-based GitOps
state, sync the dev overlay (or delete Rollout/catalog and let Argo CD re-apply
the Deployment).

## Suggested Makefile targets (shared file, not edited by this ticket)

```make
canary-up:
	@bash scripts/canary-up.sh
canary-scenario:
	@bash scripts/canary-scenario.sh
test-canary:
	@bash tests/canary_test.sh
```

## Guided tour snippet

> **Catalog v2 canary.** We patch Catalog from v1 to v2 and watch Argo Rollouts
> move Istio traffic 10% -> 50% -> 100%. Requests through the dev waypoint hit
> `/api/catalog/actuator/info` and report which version answered; at 10% about
> one in ten responses is v2, at 50% half are, and after promotion all are v2.
> Then we roll out a broken image: the canary health AnalysisRun fails, the
> Rollout aborts, and traffic returns to v1 automatically.

## Verification

`tests/canary_test.sh` runs without a cluster: it parses all manifests and
asserts the Rollout strategy (Istio VirtualService/DestinationRule subsets,
weights 10/50/100 steps, background analysis, version labels), VirtualService
routes, DestinationRule subsets, AnalysisTemplate job probe, script syntax and
`canary-up.sh` behavior against stubbed `kubectl`/`podman`/`curl`. The live
traffic-mix proof itself requires running `scripts/canary-scenario.sh` against
the kind cluster.
