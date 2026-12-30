SHELL := bash

.PHONY: help doctor test-doctor test-platform up down smoke build deploy test-catalog test-search test-members test-circulation test-fines test-notifications test-services test-e2e test-mesh verify-events verify-member-events verify-circulation-events verify-fines-events check-event-schema seed-vault test-vault-pii inspect-dlq replay-dlq test-contracts observability-up observability-down observability-instrument alerts-up alerts-down alerts-scenario test-observability test-alerts resilience-faults resilience-pod-kill resilience-demo test-resilience autoscaling-install autoscaling-verify autoscaling-demo k6-load test-autoscaling gitops-up gitops-sync gitops-drift test-gitops canary-up canary-scenario test-canary test-supply-chain supply-chain-demo supply-chain-gate backstage-install backstage-up backstage-status backstage-techdocs test-backstage scaffold-reviews test-scaffolder portability-check test-portability test-tour tour

help:
	@echo "Targets:"
	@echo "  doctor         Verify required toolchain is installed and on PATH"
	@echo "  test-doctor    Run the doctor script behavior tests"
	@echo "  test-platform  Run the platform script behavior tests (stubbed)"
	@echo "  up             Create kind cluster (local Podman), local registry, namespaces, Kong"
	@echo "  smoke          Verify namespaces, Kong probe route, registry push and in-cluster pull"
	@echo "  down           Tear down the cluster and local registry"
	@echo "  build          Build the catalog and search service jars and the frontend bundle on the host"
	@echo "  deploy         Build images, push to local registry, roll catalog + search + Meilisearch + Redis into dev"
	@echo "  test-catalog   Run catalog unit + Testcontainers integration tests (Postgres, Redpanda, Redis)"
	@echo "  test-search    Run search unit + Testcontainers integration tests (Postgres, Redpanda, Meilisearch)"
	@echo "  test-members   Run members unit + Testcontainers integration tests (Postgres, Redpanda, Vault)"
	@echo "  test-circulation  Run circulation unit + Testcontainers integration tests (Postgres, Redpanda, fake gRPC/HTTP stubs)"
	@echo "  test-fines     Run fines unit + Testcontainers integration tests (Postgres, Redpanda, Members HTTP stub)"
	@echo "  test-notifications  Run notifications unit + Testcontainers integration tests (Postgres, Redpanda, Mailpit, Members HTTP stub)"
	@echo "  test-services  Run catalog, search, members, circulation, fines and notifications service test suites"
	@echo "  test-e2e       Run Playwright journeys against the deployed platform"
	@echo "  test-mesh      Prove ambient STRICT mTLS: non-mesh denied, mesh allowed, identity/metrics"
	@echo "  verify-events  Consume and decode published catalog.events records from Redpanda"
	@echo "  verify-member-events  Consume and decode published members.events records from Redpanda"
	@echo "  verify-circulation-events  Consume and decode published circulation.events records from Redpanda"
	@echo "  verify-fines-events  Consume and decode published fines.events records from Redpanda"
	@echo "  check-event-schema  Prove the schema registry enforces BACKWARD compatibility"
	@echo "  inspect-dlq    Inspect circulation.events.dlq messages (headers + decoded payload JSON)"
	@echo "  replay-dlq     Replay circulation.events.dlq messages back to their original topic"
	@echo "  test-contracts Run BFF REST and Circulation->Catalog gRPC Pact contract tests"
	@echo "  observability-up/down/instrument  Toggle metrics/traces/logs stack (PROFILE=lean|full) and instrument services"
	@echo "  alerts-up/down/scenario  Deploy Alertmanager + Prometheus rules and run the alert scenario"
	@echo "  resilience-faults / resilience-pod-kill / resilience-demo  Fault injection and resilience scenarios"
	@echo "  autoscaling-install / autoscaling-verify / k6-load / autoscaling-demo  HPA + k6 load scenarios"
	@echo "  gitops-up / gitops-sync / gitops-drift  ArgoCD GitOps app-of-apps, overlays and drift proof"
	@echo "  canary-up / canary-scenario  Argo Rollouts Catalog canary (10/50/100%) with analysis"
	@echo "  supply-chain-demo / supply-chain-gate  Scan, SBOM, cosign sign/verify and Kyverno admission gate"
	@echo "  backstage-install / backstage-up / backstage-techdocs  Backstage IDP portal and TechDocs"
	@echo "  scaffold-reviews  Render the golden-path Reviews service from the Backstage template"
	@echo "  portability-check / tour  Profile renders/cloud swaps and the guided 11-scenario tour"
	@echo "  test-observability/test-alerts/test-resilience/test-autoscaling/test-gitops/test-canary/test-supply-chain/test-backstage/test-scaffolder/test-portability/test-tour  Run the new static/stubbed suites"

doctor:
	@bash scripts/doctor.sh

test-doctor:
	@bash tests/doctor_test.sh

test-platform:
	@bash tests/platform_test.sh

up:
	@bash scripts/platform-up.sh

down:
	@bash scripts/platform-down.sh

smoke:
	@bash scripts/host-probe.sh
	@bash scripts/platform-smoke.sh

build:
	@bash scripts/build-host.sh

deploy: build
	@bash scripts/deploy.sh

test-catalog:
	@bash scripts/test-catalog.sh

test-search:
	@bash scripts/test-search.sh

test-members:
	@bash scripts/test-members.sh

test-circulation:
	@bash scripts/test-circulation.sh

test-fines:
	@bash scripts/test-fines.sh

test-notifications:
	@bash scripts/test-notifications.sh

test-services: test-catalog test-search test-members test-circulation test-fines test-notifications

test-e2e:
	@bash scripts/e2e.sh

test-mesh:
	@bash scripts/mesh-proof.sh

verify-events:
	@bash scripts/verify-catalog-event.sh

verify-member-events:
	@bash scripts/verify-member-event.sh

verify-circulation-events:
	@bash scripts/verify-circulation-event.sh

verify-fines-events:
	@bash scripts/verify-fines-event.sh

check-event-schema:
	@bash scripts/check-event-schema.sh

seed-vault:
	@bash scripts/seed-vault.sh

test-vault-pii:
	@bash scripts/vault-pii-proof.sh

inspect-dlq:
	@bash scripts/inspect-dlq.sh

replay-dlq:
	@bash scripts/inspect-dlq.sh --replay

test-contracts:
	@bash scripts/test-contracts.sh

observability-up:
	@bash scripts/observability-up.sh $(if $(PROFILE),--profile $(PROFILE))
observability-down:
	@bash scripts/observability-down.sh
observability-instrument:
	@bash scripts/observability-instrument.sh
alerts-up:
	@bash scripts/alerts-up.sh
alerts-down:
	@bash scripts/alerts-down.sh
alerts-scenario:
	@bash scripts/alerts-scenario.sh $(ARGS)
test-observability:
	@bash tests/observability_test.sh
test-alerts:
	@bash tests/alerts_test.sh
resilience-faults:
	@bash scripts/resilience-fault-injection.sh all
resilience-pod-kill:
	@bash scripts/resilience-pod-kill.sh catalog
resilience-demo:
	@bash scripts/resilience-demo.sh
test-resilience:
	@bash tests/resilience_test.sh
autoscaling-install:
	@bash scripts/autoscaling-install.sh
autoscaling-verify:
	@bash scripts/autoscaling-verify.sh
autoscaling-demo:
	@bash scripts/autoscaling-demo.sh
k6-load:
	@bash scripts/k6-load.sh
test-autoscaling:
	@bash tests/autoscaling_test.sh
gitops-up:
	@bash scripts/gitops-up.sh
gitops-sync:
	@bash scripts/gitops-sync.sh sync dev --wait
gitops-drift:
	@bash scripts/gitops-drift-proof.sh
test-gitops:
	@bash tests/gitops_test.sh
canary-up:
	@bash scripts/canary-up.sh
canary-scenario:
	@bash scripts/canary-scenario.sh
test-canary:
	@bash tests/canary_test.sh
test-supply-chain:
	@bash tests/supply_chain_test.sh
supply-chain-demo:
	@bash scripts/supply-chain-demo.sh
supply-chain-gate:
	@bash scripts/supply-chain-gate.sh "$(IMAGE)"
backstage-install:
	@bash scripts/backstage-install.sh
backstage-up:
	@bash scripts/backstage-up.sh
backstage-status:
	@bash scripts/backstage-status.sh
backstage-techdocs:
	@bash scripts/backstage-techdocs-build.sh
test-backstage:
	@bash tests/backstage_test.sh
scaffold-reviews:
	@bash scripts/scaffold-reviews.sh
test-scaffolder:
	@bash tests/scaffolder_test.sh
portability-check:
	@bash scripts/portability-check.sh
test-portability:
	@bash tests/portability_test.sh
test-tour:
	@bash tests/tour_test.sh
tour:
	@bash scripts/tour.sh $(ARGS)
