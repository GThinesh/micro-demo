# 24: Supply chain: Trivy, Syft SBOM, cosign signing, Kyverno admission

**What to build:** A verified software supply chain: images are scanned, get an SBOM, and are signed in CI; the cluster admits only signed images via Kyverno.

**Blocked by:** 04 CI baseline: build, test gates, image to GHCR

**Status:** ready-for-agent

- [ ] CI runs Trivy vulnerability scanning with a documented failure threshold, generates an SBOM with Syft, and signs images with cosign (key-based; signing key in GitHub Secrets, local key git-ignored)
- [ ] SBOM artifacts are published and retrievable per image
- [ ] Kyverno `verifyImages` policy admits signed service images and rejects an unsigned test image at admission
- [ ] A demo/script proves both admitted and rejected cases
- [ ] Local signing path (for offline builds) is documented and works
