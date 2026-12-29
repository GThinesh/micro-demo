# 01: Tooling, WSL sizing & standalone repo bootstrap

**What to build:** A verifiability-first developer environment on the Windows/WSL laptop: every required tool installed and version-checked by one command, WSL Ubuntu memory raised to ~10 GB, and the empty `micro-demo` folder initialized as its own git repository pushed to the public GitHub repo `GThinesh/micro-demo`, with baseline repo docs skeleton.

**Blocked by:** None (can start immediately)

**Status:** resolved

- [x] Temurin JDK 25, kubectl, helm, kind, istioctl, argocd CLI, k6, sops, age, cosign, syft, and trivy are installed and resolvable on PATH
- [x] `make doctor` prints the version of every required tool and exits non-zero when any is missing
- [x] WSL Ubuntu reports ~10 GB total memory (or the documented host-permitting maximum) via `.wslconfig`, and the change is documented in the README
- [x] `micro-demo` is its own standalone git repository with its own remote (not the northern-radar repo), first commit exists, and it is pushed to public `GThinesh/micro-demo`
- [x] Baseline docs present: README (prerequisites, repo layout, quickstart placeholder), agent-skills config, the spec, and a seed architecture overview

## Comments

- 2026-12-29: Toolchain installed via winget (Temurin 25.0.5.1, kubectl 1.38.0, helm 4.3.3, kind 0.33.0, istioctl 1.32.2, argocd 3.6.7, k6 2.4.0, sops 3.13.3, age 1.4.0, cosign 3.1.7, syft 1.58.0, trivy 0.77.0) plus GNU make 4.4.1 in `C:\Users\Thinesh\bin`; `.wslconfig` raised to `memory=10GB` and verified at 9948 MB in WSL. Standalone repo initialized locally with first commit. Creating the public GitHub repo `GThinesh/micro-demo` and pushing was blocked by the auto-mode permission classifier; awaiting explicit user approval.
- 2026-12-29: User approved; public repo `GThinesh/micro-demo` created, `origin` added, `main` pushed. Ticket resolved.
