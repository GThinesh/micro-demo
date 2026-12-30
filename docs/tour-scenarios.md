# Guided tour scenario index

The eleven acceptance scenarios from the spec, how to run each, the evidence to
watch for, and the pass status recorded on **2026-12-30**. Every scenario is
runnable through the tour runner (`scripts/tour.sh <number>`); optional layers
that are not deployed are skipped with a clear reason and a command to enable
them. Read [docs/tour.md](tour.md) for the concept-by-concept explanation and
[docs/portability.md](portability.md) for profiles and cloud swaps.

Status legend: **PASS** = verified end to end on the local stack in the
referenced ticket/run; **PARTIAL** = at least one sub-step verified and one
sub-step skipped because its optional layer is not deployed; **PENDING** =
depends on an optional layer that is not deployed yet (the tour skips cleanly).
`scripts/tour.sh check` prints the current layer/script state.

| # | Scenario | How to run | Watch for (evidence) | Current pass status (2026-12-30) |
|---|---|---|---|---|
| 1 | Borrow saga happy path + unpaid-fine/suspended compensation | `scripts/tour.sh 1` → `scripts/e2e.sh e2e/loans.spec.ts e2e/fines.spec.ts`; integration: `make test-circulation` / `make test-fines` | SPA book detail Borrow, `/loans`, `/fines`, stock restored after failed borrow (compensation), `GET /api/circulation/sagas/{id}`, `make verify-circulation-events`, `make verify-fines-events` | **PASS** — Playwright loans/fines journeys and circulation/fines integration suites verified in tickets 14-15/20 |
| 2 | Return → fine accrual → notification | `scripts/tour.sh 2` → `scripts/e2e.sh e2e/notifications.spec.ts` | `/notifications` inbox, Mailpit at `http://localhost:8000/mailpit/`, `fine.accrued`/`loan.returned` events (`make verify-fines-events`, `make verify-circulation-events`) | **PASS** — Playwright notifications journey + Mailpit email verified in ticket 16 |
| 3 | Hold/waitlist: FIFO, ready notification, expiry | `scripts/tour.sh 3` → `scripts/e2e.sh e2e/holds.spec.ts`; expiry trigger: `POST /api/circulation/holds/expiry/run?asOf=<ISO>` | `/holds` queue position, return promotes next hold READY, `hold.ready` inbox/email, collect into loan, expiry passes to next hold (`make test-circulation` covers FIFO/lock/expiry) | **PASS** — Playwright holds journey + circulation FIFO/expiry tests verified in ticket 17 |
| 4 | CQRS search index lag visible, then rebuild catches up | `scripts/tour.sh 4` → `scripts/e2e.sh e2e/search.spec.ts`; lag metric `GET /api/search/actuator/metrics/search.index.lag`; rebuild `GET/POST /api/search/books/reindex` | `/api/search/books?q=clean`, new book lags then becomes searchable, rebuild state `COMPLETED`, lag metric drops to 0 | **PASS** — Playwright search journey + search index-lag/rebuild tests verified in ticket 09 |
| 5 | PII encrypted; Vault Transit key flow; audit tamper fails verification | `scripts/tour.sh 5` → `make test-vault-pii` (runs `scripts/vault-pii-proof.sh`) + live audit tamper/restore through `GET /api/circulation/audit/verify` | `/api/members/me` decrypted PII, `members` table ciphertext columns (`email_ciphertext`, `phone_ciphertext`, `address_ciphertext`, `pii_wrapped_key`), key disable → 503 / restore → 200, `/audit` Verify integrity fails on tampered row then passes after restore, MinIO anchor `audit-anchors/<date>.json` | **PASS** — live `make test-vault-pii` and audit tamper detection verified in tickets 11/18; `scripts/tour.sh 5` reruns both |
| 6 | OIDC login; JWT at Kong + services; role checks; 429 | `scripts/tour.sh 6` → `scripts/e2e.sh e2e/catalog.spec.ts e2e/members.spec.ts` + direct 401/403/200 checks | Keycloak OIDC PKCE login, anonymous catalog write `401` at Kong, member token on `/api/fines` `403`, librarian token `200`, invalid token `401`, 60-request burst yields `429` then recovers, partner route requires `X-API-Key` | **PASS** — Playwright catalog/members journeys, 401/403 role checks and Kong 429 verified in tickets 05/07/20 |
| 7 | STRICT mTLS proof; Catalog v2 canary 10% → 50% → 100% | `scripts/tour.sh 7` → `scripts/mesh-proof.sh`; canary when the optional Argo Rollouts layer (ticket 23) is deployed | Non-mesh pod denied / mesh pod allowed, ztunnel/waypoint `mutual_tls` with SPIFFE principals, canary `Rollout catalog` + VirtualService weights 10/50/100 and per-version responses | **PARTIAL** — mTLS proof PASS (`make test-mesh`); canary SKIP until the Argo Rollouts layer (`platform/delivery/canary`) is deployed |
| 8 | Fault injection → timeout/retry/circuit/fallback; pod kill reroute; HPA under k6 | `scripts/tour.sh 8` → `scripts/resilience-fault-injection.sh all`, `scripts/resilience-pod-kill.sh catalog`; HPA sub-step runs `scripts/autoscaling-demo.sh` when installed (else skip) | Borrow returns graceful `503` fallback, reserved copy released (no leaked stock), circuit state metric, 0 failed requests while a Catalog pod is killed, HPA replicas increase under k6 and settle back (`kubectl -n dev get hpa`, `kubectl top pods`) | **PENDING** — fault-injection/pod-kill scripts landed with ticket 25; HPA/k6 sub-step skipped until `scripts/autoscaling-install.sh` (ticket 26) is applied. Run `scripts/tour.sh 8` to execute on the live stack |
| 9 | Signed image admitted, unsigned rejected; SBOM; SOPS secrets | `scripts/tour.sh 9` (skips until the optional Kyverno/supply-chain layer from ticket 24 is deployed) | Kyverno `verifyImages` admits signed and rejects an unsigned test image, SBOM artifact per image, cosign verify, SOPS+age encrypted bootstrap secret material, CI Trivy/Syft/cosign steps in `.github/workflows/ci.yml` | **PENDING** — supply-chain layer (Kyverno policy, signing/SBOM/SOPS manifests, ticket 24) not deployed yet; tour skips with guidance |
| 10 | GitOps overlay change syncs; drift OutOfSync; rollback | `scripts/tour.sh 10` → `scripts/gitops-drift-proof.sh` when ArgoCD is installed (`scripts/gitops-up.sh --wait`); `scripts/gitops-sync.sh status` | ArgoCD applications `micro-demo-dev/staging/prod` Synced/Healthy, out-of-band `kubectl scale` shows OutOfSync and sync reverts it, rollback via ArgoCD restores prior revision | **PENDING** — `platform/gitops/` overlays/profiles and `scripts/gitops-*.sh` present (ticket 22), but ArgoCD is not installed on the local cluster yet; tour skips until `scripts/gitops-up.sh` is run |
| 11 | Backstage scaffolder creates Reviews service → repo, CI, ArgoCD app, catalog entry | `scripts/tour.sh 11` (skips until the host Backstage portal is started with `scripts/backstage-up.sh --detach`); local golden path `scripts/scaffold-reviews.sh` | Backstage catalog lists every service (`http://localhost:3000`), run the golden-path template, Reviews repository/PR, CI workflow, ArgoCD Application, `catalog-info.yaml` + TechDocs appear and the generated tests pass | **PENDING** — Backstage catalog entities, templates and `scripts/scaffold-reviews.sh` are present (tickets 28/29), but the host portal was not verified running in this ticket; tour skips until started |

## Running the full demo

```bash
scripts/tour.sh check                 # toolchain, cluster/Kong, optional layer matrix
scripts/tour.sh list                  # the eleven scenarios with prerequisites/status
scripts/tour.sh demo                  # doctor -> up -> smoke -> build -> deploy -> scenarios 1..11
scripts/tour.sh demo --skip-setup     # scenarios only, against the already deployed stack
scripts/tour.sh all                   # scenarios 1..11 without setup
scripts/tour.sh 1                     # one scenario by number
scripts/tour.sh pii-audit             # one scenario by slug
scripts/tour.sh 5 --dry-run           # print the scenario's commands and evidence without running
```

The runner exits `0` when every scenario passes or skips, and `1` if any
required sub-step or scenario fails. Optional layers that are absent produce
`[skip]` lines with the command that enables them:

| Optional layer | Enable command | Affects scenarios |
|---|---|---|
| Observability (lean/full) + alerts | `scripts/observability-up.sh --profile lean` (or `full`), `scripts/observability-instrument.sh`, `scripts/alerts-up.sh` | Concept evidence (dashboards, traces, logs, alerts) |
| Argo Rollouts canary | `scripts/canary-up.sh` (installs Argo Rollouts + Catalog v1/v2 Rollout) then `scripts/canary-scenario.sh` | 7 |
| HPAs + metrics-server | `scripts/autoscaling-install.sh` | 8 (HPA sub-step) |
| Kyverno supply chain | install Kyverno + policy from ticket 24 | 9 |
| ArgoCD GitOps | `scripts/gitops-up.sh --wait` | 10 |
| Backstage IDP | `scripts/backstage-up.sh --detach` | 11 |

The offline behavior tests for the runner are in `tests/tour_test.sh`; profile
and overlay checks are in `tests/portability_test.sh`.
