package com.microdemo.circulation.service;

import com.microdemo.circulation.api.ApiException;
import com.microdemo.circulation.api.LoanResponse;
import com.microdemo.circulation.config.JwtRoles;
import com.microdemo.circulation.domain.BorrowSagaState;
import com.microdemo.circulation.domain.Loan;
import com.microdemo.circulation.domain.LoanStatus;
import com.microdemo.circulation.saga.SagaRecord;
import com.microdemo.circulation.saga.SagaStateStore;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates the borrow saga (verify member via Members REST -> reserve a
 * copy via Catalog gRPC -> create the Loan and outbox event) and the return
 * flow (release the copy via Catalog gRPC -> close the loan and outbox event).
 * Every saga step is persisted in SagaStateStore before the next one runs.
 */
@Service
public class CirculationService {

    private static final Logger log = LoggerFactory.getLogger(CirculationService.class);
    private static final String BEARER_PREFIX = "Bearer ";

    private final MembersClient members;
    private final CatalogInventoryClient catalogInventory;
    private final CatalogRestClient catalogRest;
    private final LoanService loanService;
    private final SagaStateStore sagaStore;
    private final Clock clock;

    public CirculationService(MembersClient members, CatalogInventoryClient catalogInventory,
                              CatalogRestClient catalogRest, LoanService loanService,
                              SagaStateStore sagaStore, Clock clock) {
        this.members = members;
        this.catalogInventory = catalogInventory;
        this.catalogRest = catalogRest;
        this.loanService = loanService;
        this.sagaStore = sagaStore;
        this.clock = clock;
    }

    public LoanResponse borrow(UUID bookId, Jwt jwt, String authorizationHeader) {
        String bearerToken = bearerToken(authorizationHeader);
        UUID sagaId = sagaStore.start(bookId);

        MembersClient.MemberProfile member;
        try {
            member = members.fetchMe(bearerToken);
        } catch (MembersClient.MemberProfileNotFoundException error) {
            sagaStore.transition(sagaId, BorrowSagaState.FAILED, "member profile not found");
            throw new ApiException(HttpStatus.NOT_FOUND, "No member profile is linked to this account");
        } catch (MembersClient.MembersUnavailableException error) {
            sagaStore.transition(sagaId, BorrowSagaState.FAILED, "members service unavailable: " + error.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Members service is unavailable");
        }
        if (!"ACTIVE".equals(member.status())) {
            sagaStore.transition(sagaId, BorrowSagaState.FAILED, "member status is " + member.status());
            throw new ApiException(HttpStatus.CONFLICT,
                    "Member cannot borrow: status is " + member.status() + " (ACTIVE required)");
        }
        sagaStore.memberVerified(sagaId, member.id(), "member " + member.username() + " is ACTIVE");

        UUID copyId;
        try {
            List<UUID> reserved = catalogInventory.reserveCopies(bookId, 1);
            if (reserved.isEmpty()) {
                sagaStore.transition(sagaId, BorrowSagaState.FAILED, "catalog returned no reserved copies");
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Catalog inventory service is unavailable");
            }
            copyId = reserved.get(0);
        } catch (StatusRuntimeException error) {
            Status status = error.getStatus();
            String description = status.getDescription() == null || status.getDescription().isBlank()
                    ? status.getCode().name()
                    : status.getDescription();
            sagaStore.transition(sagaId, BorrowSagaState.FAILED, "reserve failed: " + description);
            throw reserveFailure(status.getCode(), bookId);
        } catch (CatalogInventoryClient.CatalogClientException error) {
            sagaStore.transition(sagaId, BorrowSagaState.FAILED, "reserve failed: " + error.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Catalog inventory service is unavailable");
        }
        sagaStore.copiesReserved(sagaId, copyId, "reserved copy " + copyId);

        CatalogRestClient.BookInfo info = catalogRest.fetchBook(bookId).orElse(null);
        Loan loan;
        try {
            loan = loanService.createLoan(
                    member.id(),
                    member.username(),
                    bookId,
                    copyId,
                    sagaId,
                    info == null ? null : info.title(),
                    info == null ? null : info.author());
        } catch (RuntimeException error) {
            log.error("Loan creation failed after reserving copy {} for book {}: {}",
                    copyId, bookId, error.getMessage(), error);
            compensate(sagaId, bookId, copyId, error.getMessage());
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not create the loan");
        }
        return LoanResponse.from(loan, sagaStore.findState(sagaId).orElse(null));
    }

    public LoanResponse returnLoan(UUID loanId, Jwt jwt) {
        Loan loan = loanService.getLoan(loanId);
        assertOwnerOrStaff(loan, jwt);
        if (loan.getStatus() == LoanStatus.RETURNED) {
            throw new ApiException(HttpStatus.CONFLICT, "Loan " + loanId + " is already returned");
        }
        try {
            catalogInventory.releaseCopies(loan.getBookId(), List.of(loan.getCopyId()));
        } catch (StatusRuntimeException error) {
            Status.Code code = error.getStatus().getCode();
            if (code == Status.Code.NOT_FOUND) {
                throw new ApiException(HttpStatus.NOT_FOUND,
                        "Book " + loan.getBookId() + " not found in catalog");
            }
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Catalog inventory service is unavailable");
        }
        Loan returned = loanService.markReturned(loanId, clock.instant());
        return LoanResponse.from(returned, sagaStore.findState(returned.getSagaId()).orElse(null));
    }

    public List<LoanResponse> listLoans(Jwt jwt) {
        List<Loan> loans = JwtRoles.hasAny(jwt, "librarian", "admin")
                ? loanService.listAll()
                : loanService.loansFor(JwtRoles.username(jwt));
        return loans.stream().map(this::toResponse).toList();
    }

    public LoanResponse getLoan(UUID loanId, Jwt jwt) {
        Loan loan = loanService.getLoan(loanId);
        assertOwnerOrStaff(loan, jwt);
        return toResponse(loan);
    }

    public SagaRecord getSaga(UUID sagaId) {
        return sagaStore.find(sagaId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Borrow saga " + sagaId + " not found"));
    }

    private LoanResponse toResponse(Loan loan) {
        return LoanResponse.from(loan, sagaStore.findState(loan.getSagaId()).orElse(null));
    }

    private void compensate(UUID sagaId, UUID bookId, UUID copyId, String cause) {
        try {
            sagaStore.transition(sagaId, BorrowSagaState.COMPENSATING, "loan creation failed: " + cause);
        } catch (RuntimeException error) {
            log.error("Unable to mark saga {} as COMPENSATING: {}", sagaId, error.getMessage());
        }
        try {
            catalogInventory.releaseCopies(bookId, List.of(copyId));
            sagaStore.transition(sagaId, BorrowSagaState.COMPENSATED, "released copy " + copyId);
        } catch (RuntimeException error) {
            log.error("Compensation failed to release copy {} for saga {}: {}", copyId, sagaId, error.getMessage());
            try {
                sagaStore.transition(sagaId, BorrowSagaState.FAILED, "compensation failed: " + error.getMessage());
            } catch (RuntimeException ignored) {
                log.error("Unable to mark saga {} as FAILED after compensation error", sagaId);
            }
        }
    }

    private static ApiException reserveFailure(Status.Code code, UUID bookId) {
        return switch (code) {
            case NOT_FOUND -> new ApiException(HttpStatus.NOT_FOUND, "Book " + bookId + " not found");
            case FAILED_PRECONDITION -> new ApiException(HttpStatus.CONFLICT,
                    "No copies of book " + bookId + " are available");
            case INVALID_ARGUMENT -> new ApiException(HttpStatus.BAD_REQUEST,
                    "Catalog rejected the reservation request");
            default -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Catalog inventory service is unavailable");
        };
    }

    private static void assertOwnerOrStaff(Loan loan, Jwt jwt) {
        if (JwtRoles.hasAny(jwt, "librarian", "admin")) {
            return;
        }
        String username = JwtRoles.username(jwt);
        if (username == null || !username.equals(loan.getMemberUsername())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only access your own loans");
        }
    }

    private static String bearerToken(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, BEARER_PREFIX, 0, 7)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "A bearer token is required");
        }
        String token = authorizationHeader.substring(7).trim();
        if (token.isEmpty()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "A bearer token is required");
        }
        return token;
    }
}
