# 29: Golden path: scaffold Reviews service from template

**What to build:** Self-service service creation: a Backstage golden-path template scaffolds a new Spring Boot "Reviews" service with the standard skeleton, CI, observability defaults, mesh enrollment, ArgoCD application, catalog entry, and TechDocs — and it actually builds, deploys, and appears in the catalog.

**Blocked by:** 28 Backstage IDP: catalog, TechDocs, dashboard links, 24 Supply chain: Trivy, Syft SBOM, cosign signing, Kyverno admission, 04 CI baseline: build, test gates, image to GHCR, 22 GitOps: ArgoCD app-of-apps, dev/staging/prod overlays, drift & rollback

**Status:** ready-for-agent

- [ ] Backstage Software Template (golden path) exists and its generation is validated
- [ ] Running the template creates a repository/PR for the Reviews service containing: working Spring Boot skeleton, CI workflow, container build, observability defaults, mesh enrollment, ArgoCD Application, catalog-info, and TechDocs skeleton
- [ ] The generated service's tests pass, its pipeline builds/scans/signs an image, ArgoCD syncs it, mTLS applies to it, and its catalog entry appears in Backstage
- [ ] The scaffold flow is documented in the guided tour
