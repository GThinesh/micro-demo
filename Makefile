SHELL := bash

.PHONY: help doctor test-doctor

help:
	@echo "Targets:"
	@echo "  doctor       Verify required toolchain is installed and on PATH"
	@echo "  test-doctor  Run the doctor script behavior tests"

doctor:
	@bash scripts/doctor.sh

test-doctor:
	@bash tests/doctor_test.sh
