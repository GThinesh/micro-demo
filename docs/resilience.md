# Resilience: fault injection, graceful degradation and pod-kill rerouting (ticket 25)

This page documents the platform-side resilience artifacts for the Circulation →
Fines borrow path and Catalog traffic. The scenario scripts drive the deployed
system through Kong; tests in `tests/resilience_test.sh` exercise the same
scripts at their `kubectl`/`curl` seam with stubs and validate the manifests.

## Artifacts

| Path | Purpose |
|---|---|
| `platform/resilience/fault-fines-abort.yaml` | Istio `VirtualService` that aborts 100% of `/api/fines` calls to `fines.dev.svc.cluster.local` with HTTP 500 |
| `platform/resilience/fault-fines-delay.yaml` | Istio `VirtualService` that adds a 2-second fixed delay to 100% of Fines calls |
| `platform/resilience/fines-resilience.yaml` | `DestinationRule` for Fines: connection-pool bounds + outlier detection (3 consecutive 5xx, 30s ejection) |
| `platform/resilience/catalog-resilience.yaml` | `DestinationRule` for Catalog: connection-pool bounds + outlier detection for pod-kill rerouting |
| `scripts/resilience-fault-injection.sh` | Applies/removes the Fines fault, asserts graceful degradation, compensation, recovery and waypoint metrics |
| `scripts/resilience-pod-kill.sh` | Scales a service to >= 2 replicas, streams requests through Kong, deletes one pod, asserts zero failed requests |
| `scripts/resilience-demo.sh` | Applies the destination policies and runs both scenarios |
| `tests/resilience_test.sh` | Cluster-free behavior tests (YAML fields + stubbed scripts) |

## How the fault and fallback work

The `dev` namespace is enrolled in Istio ambient mode with a namespace
waypoint (`platform/istio.yaml`), so Istio L7 `VirtualService` fault rules are
enforced by the waypoint when Circulation calls
`http://fines.dev.svc.cluster.local:8080/api/fines/me/summary`.

1. **Abort (HTTP 500)** — Circulation's `FinesClient` sees a non-2xx response,
   raises `FinesUnavailableException`, the borrow saga transitions to
   `COMPENSATING`, releases the reserved Catalog copy via gRPC
   (`ReleaseCopies`), records `COMPENSATED`, and returns **HTTP 503**
   `{"detail":"Fines service is unavailable"}`. No loan row is created and
   Catalog stock returns to its baseline. This is the defined fallback outcome
   for an unavailable Fines dependency (fail closed, reserve-then-release).
2. **Delay (2s)** — `FinesClient` has a 3-second per-request timeout
   (`circulation.fines.timeout-ms=3000`). A 2s mesh delay is observable in the
   borrow latency (>= 1.5s) and normally still returns 201; if the caller's
   timeout is configured lower or Fines fails under load, the script accepts a
   graceful 503 with compensation instead, and never tolerates leaked stock.
3. **Recovery** — Both scenarios delete the fault manifest and poll until a
   borrow succeeds again (201), then return the loan and verify stock is back
   to baseline.

Because the waypoint processes the faulted request, the waypoint exposes the
result in `/stats/prometheus` (`istio_requests_total{...,response_code="500",
destination_service="fines.dev.svc.cluster.local"}`). The script port-forwards
`deploy/waypoint` port 15020 and records the matching sample, plus optional
`circuit_breakers` stats if present. Set `RESILIENCE_SKIP_METRICS=1` to skip
the scrape.

### Service-side gap (honest status)

The ticket checklist asks for Circulation to call Fines through **Resilience4j**
with timeout, limited retries, a circuit breaker with a defined fallback, and
circuit state as a metric, with unit tests. In this repository at the time of
writing:

- `services/circulation/pom.xml` has no Resilience4j dependency.
- `FinesClient` has a 3s timeout and fails closed, and `CirculationService`
  compensates on failure (verified by existing integration tests), but there
  are no retries, no in-process circuit breaker and no `resilience4j_circuitbreaker_state`
  Micrometer metric.

This worker's file ownership excluded `services/circulation/**` and
`services/**/pom.xml`, so those application changes were not made here. The
platform manifests (`fines-resilience.yaml` outlier detection/connection pool),
the graceful-degradation script, and the waypoint HTTP 500 metric are the
platform-side implementation; adding Resilience4j (`resilience4j-spring-boot3`
or direct `Resilience4j` decorators around `FinesClient.fetchSummary`,
Micrometer registry exposure, and unit tests for timeout/retry/circuit-open
fallback) remains a service-module follow-up.

## Running the scenarios

Prerequisites: a deployed dev platform (`make deploy`) with Kong at
`http://localhost:8000` and `dev` enrolled in ambient mode.

```bash
# Fines HTTP 500 abort, 2s delay, compensation and recovery
bash scripts/resilience-fault-injection.sh all

# Just one fault type
bash scripts/resilience-fault-injection.sh abort
bash scripts/resilience-fault-injection.sh delay

# Pod kill with traffic rerouting (catalog or bff)
bash scripts/resilience-pod-kill.sh catalog
bash scripts/resilience-pod-kill.sh bff

# Policies + all scenarios
bash scripts/resilience-demo.sh

# Cluster-free tests
bash tests/resilience_test.sh
```

The fault script creates a fresh fixture book via the librarian account,
borrows as `member1`, and requires `member1` to be ACTIVE with fewer than 5
active loans and no unpaid fines (same demo accounts used by the E2E suite).
Fault manifests are removed in an `EXIT` trap even on failure.

Useful environment overrides: `FAULT_PROPAGATION_SECONDS` (default 2),
`FAULT_ATTEMPTS` (3), `RECOVERY_ATTEMPTS` (6), `RECOVERY_INTERVAL` (1),
`RESILIENCE_TIMEOUT` (20), `RESILIENCE_SKIP_METRICS` (0),
`WAYPOINT_METRICS_PORT` (18030). Pod-kill overrides: `POD_KILL_TARGET`,
`POD_KILL_REPLICAS` (2), `POD_KILL_DURATION` (15), `POD_KILL_DELAY` (3),
`POD_KILL_INTERVAL` (0.5).

## Verification performed

- `bash tests/resilience_test.sh` → 5 passed, 0 failed. It validates YAML fields
  (VirtualService hosts/fault abort 500/delay 2s, DestinationRule pools and
  outlier detection) and runs the real scripts with stub `kubectl`/`curl` for:
  abort + delay degradation/compensation/recovery, failure when the borrow does
  not degrade, pod-kill zero-failure rerouting, and failure when probes fail.
- `bash -n` on all scripts and `k6 inspect tests/k6/load.js` (autoscaling test)
  passed.
- **Not live-verified**: this worker was instructed not to run cluster-mutating
  commands, so the scripts have not been executed against the kind cluster and
  the Istio waypoint fault/outlier behaviour has not been observed live here.
  The expected live outputs are described above; live execution requires
  `make deploy` then `bash scripts/resilience-demo.sh`.

## Suggested shared-file integration

Add to `Makefile` (and `.PHONY`):

```make
test-resilience:
	@bash tests/resilience_test.sh

resilience-faults:
	@bash scripts/resilience-fault-injection.sh all

resilience-pod-kill:
	@bash scripts/resilience-pod-kill.sh catalog

resilience-demo:
	@bash scripts/resilience-demo.sh
```

Optionally document these targets under Resilience in `README.md` and mention
the two destination policies in `docs/architecture.md`. CI can add a job
running `bash tests/resilience_test.sh`. If desired, `scripts/deploy.sh` can
apply `platform/resilience/fines-resilience.yaml` and
`platform/resilience/catalog-resilience.yaml` after the services roll out.
