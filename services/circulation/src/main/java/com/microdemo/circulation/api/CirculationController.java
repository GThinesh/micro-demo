package com.microdemo.circulation.api;

import com.microdemo.circulation.service.CirculationService;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@Tag(name = "Loans", description = "Borrowing, returning and persisted borrow-saga state")
@SecurityRequirement(name = "bearerAuth")
public class CirculationController {

    private final CirculationService circulationService;

    public CirculationController(CirculationService circulationService) {
        this.circulationService = circulationService;
    }

    @PostMapping("/loans")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Borrow an available book",
            description = "Runs the borrow saga: verifies the member is ACTIVE, enforces the max-active-loans "
                    + "limit, reserves a copy over Catalog gRPC, checks unpaid fines via Fines, then creates a "
                    + "14-day loan and records loan.borrowed. A fines refusal compensates by releasing the copy.")
    public LoanResponse borrow(@Valid @RequestBody BorrowRequest request,
                               @AuthenticationPrincipal Jwt jwt,
                               @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                               @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return circulationService.borrow(request.bookId(), jwt, authorization, idempotencyKey);
    }

    @GetMapping("/loans")
    @Operation(summary = "List loans",
            description = "Members see their own loans; librarians and admins see all loans.")
    public List<LoanResponse> listLoans(@AuthenticationPrincipal Jwt jwt) {
        return circulationService.listLoans(jwt);
    }

    @GetMapping("/loans/{id}")
    @Operation(summary = "Get a loan with its current borrow-saga state",
            description = "Owner or librarian/admin only.")
    public LoanResponse getLoan(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return circulationService.getLoan(id, jwt);
    }

    @PostMapping("/loans/{id}/return")
    @Operation(summary = "Return a borrowed book",
            description = "Releases the copy through Catalog gRPC, closes the loan and records loan.returned. "
                    + "Owner or librarian/admin only.")
    public LoanResponse returnLoan(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return circulationService.returnLoan(id, jwt);
    }

    @GetMapping("/sagas/{id}")
    @Operation(summary = "Get a borrow saga and its persisted transition history",
            description = "Returns the current state, failure reason and every persisted transition.")
    public SagaResponse getSaga(@PathVariable UUID id) {
        return SagaResponse.from(circulationService.getSaga(id));
    }
}
