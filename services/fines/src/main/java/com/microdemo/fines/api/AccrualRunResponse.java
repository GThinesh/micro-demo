package com.microdemo.fines.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

@Schema(description = "Result of an accrual run as of a chosen instant")
public record AccrualRunResponse(
        Instant asOf,
        int loansProcessed,
        int finesAccrued,
        long totalAccrued,
        List<String> delinquentMembers) {
}
