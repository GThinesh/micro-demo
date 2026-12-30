package com.microdemo.circulation.api;

import com.microdemo.circulation.service.HoldService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

@RestController
@Tag(name = "Holds", description = "FIFO waitlist for unavailable titles, hold-ready pickup and expiry")
@SecurityRequirement(name = "bearerAuth")
public class HoldController {

    private final HoldService holdService;
    private final Clock clock;

    public HoldController(HoldService holdService, Clock clock) {
        this.holdService = holdService;
        this.clock = clock;
    }

    @PostMapping("/holds")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Place a hold on a title with no available copies",
            description = "Appends the signed-in member to the FIFO waitlist under a Redis distributed lock "
                    + "and returns the hold with its 1-based queue position. Requires an ACTIVE member and a "
                    + "title with zero available copies; duplicate active holds are rejected.")
    public HoldResponse placeHold(@Valid @RequestBody HoldRequest request,
                                  @AuthenticationPrincipal Jwt jwt,
                                  @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                  @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return holdService.placeHold(request.bookId(), jwt, authorization, idempotencyKey);
    }

    @GetMapping("/holds")
    @Operation(summary = "List holds",
            description = "Members see their own holds with queue position/status; librarians and admins see all.")
    public List<HoldResponse> listHolds(@AuthenticationPrincipal Jwt jwt) {
        return holdService.listHolds(jwt);
    }

    @GetMapping("/holds/{id}")
    @Operation(summary = "Get a hold", description = "Owner or librarian/admin only.")
    public HoldResponse getHold(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return holdService.getHold(id, jwt);
    }

    @PostMapping("/holds/{id}/collect")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Collect a READY hold into a loan",
            description = "Runs the borrow checks (ACTIVE member, max active loans, no unpaid fines) and "
                    + "creates the Loan for the hold's already-reserved copy; marks the hold FULFILLED. "
                    + "Owner only.")
    public LoanResponse collectHold(@PathVariable UUID id,
                                    @AuthenticationPrincipal Jwt jwt,
                                    @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        return holdService.collectHold(id, jwt, authorization);
    }

    @PostMapping("/holds/expiry/run")
    @Operation(summary = "Run hold expiry as of a chosen instant (demo/ops trigger)",
            description = "Librarian or admin only. The scheduled job runs the same expiry pass automatically; "
                    + "the optional asOf query parameter (ISO-8601 instant, defaults to now) lets demos and "
                    + "tests prove the 3-day pickup window without waiting days.")
    public ExpiryRunResponse runExpiry(@RequestParam(required = false) String asOf,
                                       @AuthenticationPrincipal Jwt jwt) {
        return holdService.expireHolds(parseAsOf(asOf), jwt);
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
