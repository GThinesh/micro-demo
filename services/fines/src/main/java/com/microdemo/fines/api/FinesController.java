package com.microdemo.fines.api;

import com.microdemo.fines.service.FinesService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

@RestController
@Tag(name = "Fines", description = "Overdue fines, payments and delinquency thresholds")
@SecurityRequirement(name = "bearerAuth")
public class FinesController {

    private final FinesService finesService;
    private final Clock clock;

    public FinesController(FinesService finesService, Clock clock) {
        this.finesService = finesService;
        this.clock = clock;
    }

    @GetMapping("/me")
    @Operation(summary = "Get the signed-in member's fines and outstanding balance",
            description = "Resolves the caller's member profile through Members and returns their fines, "
                    + "total outstanding, daily rate and delinquency threshold.")
    public MemberFinesResponse myFines(@AuthenticationPrincipal Jwt jwt) {
        return finesService.getMemberFines(jwt);
    }

    @GetMapping("/me/summary")
    @Operation(summary = "Get the signed-in member's compact outstanding summary",
            description = "Used by the borrow saga to block borrowing when any unpaid fine exists.")
    public FineSummaryResponse mySummary(@AuthenticationPrincipal Jwt jwt) {
        return finesService.getMemberSummary(jwt);
    }

    @GetMapping
    @Operation(summary = "List all fines", description = "Librarian or admin only.")
    public List<FineResponse> listFines(@AuthenticationPrincipal Jwt jwt) {
        return finesService.listAllFines(jwt);
    }

    @GetMapping("/{id}")
    @Operation(summary = "View a fine", description = "Owner or librarian/admin only.")
    public FineResponse getFine(@PathVariable UUID id,
                                @AuthenticationPrincipal Jwt jwt) {
        return finesService.getFine(id, jwt);
    }

    @PostMapping("/{id}/pay")
    @Operation(summary = "Pay a fine in full",
            description = "Records a payment for the full outstanding balance, marks the fine PAID and "
                    + "emits fine.paid. Owner or librarian/admin only; a paid fine returns 409.")
    public FineResponse payFine(@PathVariable UUID id,
                                @AuthenticationPrincipal Jwt jwt,
                                @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return finesService.payFine(id, jwt, idempotencyKey);
    }

    @PostMapping("/accrual/run")
    @Operation(summary = "Run overdue accrual as of a chosen instant (demo/ops trigger)",
            description = "Librarian or admin only. The scheduled job runs the same idempotent accrual "
                    + "automatically; the optional asOf query parameter (ISO-8601 instant, defaults to now) "
                    + "lets demos and tests prove overdue accrual without waiting days.")
    public AccrualRunResponse runAccrual(@RequestParam(required = false) String asOf) {
        return finesService.accrueActiveLoans(parseAsOf(asOf));
    }

    private Instant parseAsOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return clock.instant();
        }
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Invalid asOf timestamp; expected an ISO-8601 instant such as 2026-01-01T00:00:00Z");
        }
    }
}
