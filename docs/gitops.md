# GitOps with Argo CD and Kustomize overlays

Ticket 22 delivers the library platform from Git: Argo CD runs an app-of-apps
Application that syncs workload manifests into the `dev`, `staging` and `prod`
namespaces, with a Kustomize base/overlay layout, toggleable `observability`,
`gitops` and `IDP` layer components, and scripts to install, sync, prove drift
detection and roll back.

## Layout

```
platform/gitops/
  argocd/
    argocd-cm.yaml                 # kustomize.buildOptions: --load-restrictor LoadRestrictionsNone
    appproject.yaml                # AppProject micro-demo (destinations dev/staging/prod/argocd)
    app-of-apps.yaml               # root Application "micro-demo-apps" -> platform/gitops/apps
  apps/
    dev.yaml                       # Application micro-demo-dev, automated sync + selfHeal
    staging.yaml                   # Application micro-demo-staging, manual sync
    prod.yaml                      # Application micro-demo-prod, manual sync
  base/kustomization.yaml          # references services/*/k8s/*.yaml + frontend/k8s/frontend.yaml in place
  overlays/{dev,staging,prod}/     # namespace, image tags, replicas, micro-demo-env ConfigMap, annotations
  components/{observability,gitops,idp}/  # Kustomize Components (labels + layer ConfigMap)
  profiles/{core,observability,gitops,idp,full}/  # toggle core + optional layers via kubectl apply -k
```

The base reuses the existing service-owned manifests without copying or editing
them. Kustomize normally refuses files outside the kustomization root, so local
builds pass `--load-restrictor=LoadRestrictionsNone` (wrapped below) and Argo CD
gets the same flag through `platform/gitops/argocd/argocd-cm.yaml`
(`kustomize.buildOptions`).

Overlay differences:

| Overlay | Namespace | Image tag | Replicas (catalog/bff/frontend) | Config |
|---|---|---|---|---|
| dev | `dev` | `:dev` | 1 / 1 / 1 | `ENVIRONMENT=dev`, `LOG_LEVEL=INFO`, `FEATURE_CANARY=false` |
| staging | `staging` | `:staging` | 2 / 1 / 2 | `ENVIRONMENT=staging`, `LOG_LEVEL=DEBUG`, `FEATURE_CANARY=true` |
| prod | `prod` | `:prod` | 2 / 2 / 3 | `ENVIRONMENT=prod`, `LOG_LEVEL=WARN`, `FEATURE_CANARY=false` |

`dev` is auto-synced (`prune: true`, `selfHeal: true`). `staging` and `prod` are
manual-sync Applications so the single-node kind cluster only runs those
workloads when demonstrated; data stores and namespace secrets are still
dev-scoped in this local demo, so staging/prod pods require environment secrets
and backing services before they become Ready. The synced resources themselves
(Deployments, Services, ConfigMaps) are created in the target namespaces.

## Profiles and memory budget

Optional layers are Kustomize Components that add a layer label to every pod
template and a `layer-<name>` ConfigMap. Profiles compose the dev overlay with
zero or more components:

| Profile | Command | Layers |
|---|---|---|
| core | `kubectl apply -k platform/gitops/profiles/core` | none |
| observability | `kubectl apply -k platform/gitops/profiles/observability` | observability |
| gitops | `kubectl apply -k platform/gitops/profiles/gitops` | gitops |
| idp | `kubectl apply -k platform/gitops/profiles/idp` | idp |
| full | `kubectl apply -k platform/gitops/profiles/full` | all three |

Local render (required because the base references service manifests):

```bash
kubectl kustomize --load-restrictor=LoadRestrictionsNone platform/gitops/overlays/dev
kubectl kustomize --load-restrictor=LoadRestrictionsNone platform/gitops/profiles/full
```

**Core profile memory budget:** the `core` slice (7 Spring Boot services +
frontend, from the existing manifests) requests **1.70 GiB** and is capped at
**4.19 GiB (4288 Mi)**, which fits the documented **2 GiB requests / 4.5 GiB
limits** budget for the core service slice inside the ~10 GB Podman WSL2
machine. `tests/gitops_test.sh` renders `profiles/core` and enforces that budget
(hard limit 4608 Mi limits / 2048 Mi requests). The observability stack,
Argo CD, Argo Rollouts, Kyverno and Backstage are outside this slice and remain
optional layers.

## Runbook

1. Install Argo CD and the app-of-apps (requires the repo pushed to
   `https://github.com/GThinesh/micro-demo.git`, branch `main`; edit the repo URL
   in `platform/gitops/argocd/` and `platform/gitops/apps/` for a fork):

   ```bash
   bash scripts/gitops-up.sh
   ```

   The script creates namespace `argocd`, applies Argo CD v3.6.7
   (`ARGOCD_VERSION` override), waits for server/repo-server/controller, applies
   `argocd-cm.yaml`, restarts `argocd-repo-server`, then applies the AppProject
   and root Application.

2. Check status and sync:

   ```bash
   bash scripts/gitops-sync.sh status
   bash scripts/gitops-sync.sh sync dev --wait       # dev is also auto-synced
   bash scripts/gitops-sync.sh sync staging --wait   # manual environments
   bash scripts/gitops-sync.sh sync prod --wait
   ```

   `sync` patches the Application `operation.sync` (equivalent to
   `argocd app sync`), and `--revision REV` targets a specific git revision.

3. Change an overlay in Git (for example `.spec.replicas` or the
   `micro-demo-env` literals in `platform/gitops/overlays/dev/kustomization.yaml`),
   commit and push to `main`. The automated dev sync applies it within Argo CD's
   poll interval; `kubectl -n dev get configmap -l app.kubernetes.io/part-of=micro-demo`
   and `kubectl -n dev get deployment` show the result. Staging/prod sync when
   you run the helper (or click Sync in the UI).

4. Drift detection and revert:

   ```bash
   bash scripts/gitops-drift-proof.sh --app dev --no-rollback
   ```

   The script scales `dev/frontend` out of band, polls until Application
   `micro-demo-dev` reports `OutOfSync`, triggers an Argo CD sync, and asserts
   the Deployment is back to the Git-desired replica count and `Synced`.
   Manual equivalent: `kubectl -n dev scale deployment/frontend --replicas=2`,
   `bash scripts/gitops-sync.sh status dev`, then
   `bash scripts/gitops-sync.sh sync dev --wait`.

5. Rollback to a previous revision:

   Argo CD keeps `status.history` entries per Application. With at least two
   syncs recorded (change the overlay, push, sync, change it back, push, sync):

   ```bash
   bash scripts/gitops-drift-proof.sh --app dev --revision <previous-git-sha>
   # or from Argo CD UI: History -> Rollback, or argocd app rollback micro-demo-dev <history-id>
   bash scripts/gitops-sync.sh rollback dev          # picks status.history[1].revision
   ```

   `gitops-drift-proof.sh` temporarily disables automated sync while checking
   rollback, verifies `status.sync.revision` matches the previous revision and
   `Healthy`, then restores automated sync. For a pure GitOps rollback, revert
   the overlay commit with `git revert` and let Argo CD sync the reverted state.

The Argo CD UI is reachable with
`kubectl -n argocd port-forward svc/argocd-server 8080:443` (user `admin`,
password from secret `argocd-initial-admin-secret`).

## Suggested Makefile targets (shared file, not edited by this ticket)

```make
gitops-up:
	@bash scripts/gitops-up.sh
gitops-sync:
	@bash scripts/gitops-sync.sh sync dev --wait
gitops-drift:
	@bash scripts/gitops-drift-proof.sh
test-gitops:
	@bash tests/gitops_test.sh
```

## CI

Add `bash tests/gitops_test.sh` as a lightweight job/step (no cluster needed;
uses Python yaml parsing and `kubectl kustomize`). No `.github/workflows/ci.yml`
change was made by this ticket.
