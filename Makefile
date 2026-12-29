SHELL := bash

WSL_DISTRO ?= Ubuntu
WSL = MSYS_NO_PATHCONV=1 wsl.exe -d "$(WSL_DISTRO)" --cd "$(CURDIR)" --

.PHONY: help doctor test-doctor test-platform check-distro up down smoke build deploy test-catalog test-search test-members test-circulation test-fines test-notifications test-services test-e2e test-mesh verify-events verify-member-events verify-circulation-events verify-fines-events check-event-schema seed-vault test-vault-pii

help:
	@echo "Targets:"
	@echo "  doctor         Verify required toolchain is installed and on PATH"
	@echo "  test-doctor    Run the doctor script behavior tests"
	@echo "  test-platform  Run the platform script behavior tests (stubbed)"
	@echo "  up             Create kind cluster (Podman in WSL), local registry, namespaces, Kong"
	@echo "  smoke          Verify namespaces, Kong probe route, registry push and in-cluster pull"
	@echo "  down           Tear down the cluster and local registry"
	@echo "  build          Build the catalog and search service jars and the frontend bundle on the host"
	@echo "  deploy         Build images, push to local registry, roll catalog + search + Meilisearch + Redis into dev"
	@echo "  test-catalog   Run catalog unit + Testcontainers integration tests in WSL (Postgres, Redpanda, Redis)"
	@echo "  test-search    Run search unit + Testcontainers integration tests in WSL (Postgres, Redpanda, Meilisearch)"
	@echo "  test-members   Run members unit + Testcontainers integration tests in WSL (Postgres, Redpanda, Vault)"
	@echo "  test-circulation  Run circulation unit + Testcontainers integration tests in WSL (Postgres, Redpanda, fake gRPC/HTTP stubs)"
	@echo "  test-fines     Run fines unit + Testcontainers integration tests in WSL (Postgres, Redpanda, Members HTTP stub)"
	@echo "  test-notifications  Run notifications unit + Testcontainers integration tests in WSL (Postgres, Redpanda, Mailpit, Members HTTP stub)"
	@echo "  test-services  Run catalog, search, members, circulation, fines and notifications service test suites in WSL"
	@echo "  test-e2e       Run Playwright journeys against the deployed platform"
	@echo "  test-mesh      Prove ambient STRICT mTLS: non-mesh denied, mesh allowed, identity/metrics"
	@echo "  verify-events  Consume and decode published catalog.events records from Redpanda"
	@echo "  verify-member-events  Consume and decode published members.events records from Redpanda"
	@echo "  verify-circulation-events  Consume and decode published circulation.events records from Redpanda"
	@echo "  verify-fines-events  Consume and decode published fines.events records from Redpanda"
	@echo "  check-event-schema  Prove the schema registry enforces BACKWARD compatibility"

check-distro:
	@case "$(WSL_DISTRO)" in *[!A-Za-z0-9._-]*) echo "invalid WSL_DISTRO: $(WSL_DISTRO)" >&2; exit 1;; esac

doctor:
	@bash scripts/doctor.sh

test-doctor:
	@bash tests/doctor_test.sh

test-platform:
	@bash tests/platform_test.sh

up: check-distro
	@$(WSL) bash scripts/platform-up.sh

down: check-distro
	@$(WSL) bash scripts/platform-down.sh

smoke: check-distro
	@bash scripts/host-probe.sh
	@$(WSL) bash scripts/platform-smoke.sh

build:
	@bash scripts/build-host.sh

deploy: build check-distro
	@$(WSL) bash scripts/deploy-wsl.sh

test-catalog: check-distro
	@$(WSL) bash scripts/test-catalog.sh

test-search: check-distro
	@$(WSL) bash scripts/test-search.sh

test-members: check-distro
	@$(WSL) bash scripts/test-members.sh

test-circulation: check-distro
	@$(WSL) bash scripts/test-circulation.sh

test-fines: check-distro
	@$(WSL) bash scripts/test-fines.sh

test-notifications: check-distro
	@$(WSL) bash scripts/test-notifications.sh

test-services: test-catalog test-search test-members test-circulation test-fines test-notifications

test-e2e:
	@bash scripts/e2e.sh

test-mesh: check-distro
	@$(WSL) bash scripts/mesh-proof.sh

verify-events: check-distro
	@$(WSL) bash scripts/verify-catalog-event.sh

verify-member-events: check-distro
	@$(WSL) bash scripts/verify-member-event.sh

verify-circulation-events: check-distro
	@$(WSL) bash scripts/verify-circulation-event.sh

verify-fines-events: check-distro
	@$(WSL) bash scripts/verify-fines-event.sh

check-event-schema: check-distro
	@$(WSL) bash scripts/check-event-schema.sh

seed-vault: check-distro
	@$(WSL) bash scripts/seed-vault.sh

test-vault-pii: check-distro
	@$(WSL) bash scripts/vault-pii-proof.sh
