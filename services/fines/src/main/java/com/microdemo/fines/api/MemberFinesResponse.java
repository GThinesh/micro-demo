package com.microdemo.fines.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

@Schema(description = "The signed-in member's fines with their total unpaid balance")
public record MemberFinesResponse(
        UUID memberId,
        List<FineResponse> fines,
        long totalOutstanding,
        String currency,
        long dailyRate,
        long delinquencyThreshold,
        boolean delinquent) {
}
