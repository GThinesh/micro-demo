# 22: GitOps: ArgoCD app-of-apps, dev/staging/prod overlays, drift & rollback

**What to build:** Declarative delivery from Git: ArgoCD syncs every application into per-environment namespaces from Kustomize overlays, and drift or a bad change can be detected and rolled back from ArgoCD.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong, 04 CI baseline: build, test gates, image to GHCR

**Status:** ready-for-agent

- [ ] ArgoCD is installed and an app-of-apps application syncs workload manifests from the repository into the `dev`, `staging`, and `prod` namespaces
- [ ] Kustomize overlays exist per environment (image tags, replicas, config) and optional layers (observability, gitops, IDP) are toggleable components/profiles
- [ ] Changing an overlay in Git is synced by ArgoCD (automatically or via documented sync) and the change is observable in the cluster
- [ ] Manual `kubectl` drift shows the application as OutOfSync and can be reverted via ArgoCD
- [ ] Rolling back to a previous revision from ArgoCD restores the prior state
- [ ] The `core` profile fits the documented memory budget
