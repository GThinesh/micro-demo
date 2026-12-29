SHELL := bash

WSL_DISTRO ?= Ubuntu
WSL = MSYS_NO_PATHCONV=1 wsl.exe -d "$(WSL_DISTRO)" --cd "$(CURDIR)" --

.PHONY: help doctor test-doctor test-platform check-distro up down smoke

help:
	@echo "Targets:"
	@echo "  doctor         Verify required toolchain is installed and on PATH"
	@echo "  test-doctor    Run the doctor script behavior tests"
	@echo "  test-platform  Run the platform script behavior tests (stubbed)"
	@echo "  up             Create kind cluster (Podman in WSL), local registry, namespaces, Kong"
	@echo "  smoke          Verify namespaces, Kong probe route, registry push and in-cluster pull"
	@echo "  down           Tear down the cluster and local registry"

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
