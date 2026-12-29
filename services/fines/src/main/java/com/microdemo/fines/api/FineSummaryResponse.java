package com.microdemo.fines.api;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Compact outstanding balance used by Circulation's borrow saga eligibility check")
public record FineSummaryResponse(
        long totalOutstanding,
        String currency,
        long delinquencyThreshold,
        boolean delinquent) {
}
