# 28: Backstage IDP: catalog, TechDocs, dashboard links

**What to build:** An internal developer portal showing every service in a software catalog with ownership, lifecycle, documentation, and links to its dashboards and ArgoCD application.

**Blocked by:** 22 GitOps: ArgoCD app-of-apps, dev/staging/prod overlays, drift & rollback, 21 Observability baseline: OTel, Prometheus, Grafana, Loki, Tempo, dashboards

**Status:** ready-for-agent

- [ ] Minimal Backstage (Catalog + Scaffolder + TechDocs plugins) starts via a documented make target as a host Node process (outside the WSL memory cap)
- [ ] Catalog entities exist for every service with owner, lifecycle, system/domain grouping, TechDocs, Grafana dashboard, and ArgoCD links
- [ ] Catalog entities are ingested from the repository rather than being hand-maintained in the portal
- [ ] TechDocs render for each service
- [ ] The portal is reachable and lists all catalog entries
