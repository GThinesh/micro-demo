# 30: Portability overlays, guided tour & demo script

**What to build:** The finishing layer that makes the showcase teachable and portable: free-tier cloud portability overlays and docs, a guided tour mapping every concept to its evidence, and a consolidated demo script covering all eleven acceptance scenarios.

**Blocked by:** 23 Progressive delivery: Catalog v2 canary via Argo Rollouts + Istio, 26 Autoscaling: HPA + k6 load, 27 Alerts: Alertmanager rules with visible sink, 29 Golden path: scaffold Reviews service from template

**Status:** ready-for-agent

- [ ] GKE zonal free-tier overlay renders valid manifests through Kustomize; config swaps for GCS (in place of MinIO), Cloud SQL (in place of local Postgres), and Grafana Cloud free-tier telemetry are documented
- [ ] Guided tour document explains every concept from the spec and points to the exact command, dashboard, trace, or UI evidence for each
- [ ] Consolidated scenario index lists all eleven acceptance scenarios with how to run each and current pass status
- [ ] End-to-end demo script walks a presenter from cluster up through the scenarios
- [ ] `GLOSSARY.md` and ADRs exist at the repo root and match the vocabulary used across the codebase
