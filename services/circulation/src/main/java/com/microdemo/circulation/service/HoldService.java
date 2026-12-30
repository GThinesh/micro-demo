package com.microdemo.circulation.service;

import com.microdemo.circulation.api.ApiException;
import com.microdemo.circulation.api.ExpiryRunResponse;
import com.microdemo.circulation.api.HoldResponse;
import com.microdemo.circulation.api.LoanResponse;
import com.microdemo.circulation.audit.AuditService;
import com.microdemo.circulation.config.JwtRoles;
import com.microdemo.circulation.domain.BorrowPolicy;
import com.microdemo.circulation.domain.Hold;
import com.microdemo.circulation.domain.HoldPolicy;
import com.microdemo.circulation.domain.HoldStatus;
import com.microdemo.circulation.domain.Loan;
import com.microdemo.circulation.events.OutboxWriter;
import com.microdemo.circulation.repository.HoldRepository;
import com.microdemo.circulation.saga.SagaStateStore;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Holds/waitlist orchestrator. Placement appends to the FIFO queue under a
 * Redis distributed lock (serialized per book). A return or expiry promotes
 * the next WAITING hold to READY: it reserves a copy through Catalog gRPC,
 * sets the pickup deadline and records hold.ready in the outbox so
 * Notifications notifies the member. Collecting a READY hold runs the borrow
 * checks and creates the Loan against the already-reserved copy.
 */
@Service
public class HoldService {

    private static final Logger log = LoggerFactory.getLogger(HoldService.class);
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String LOCK_KEY_PREFIX = "circulation:holds:lock:";

    private final HoldRepository holds;
    private final HoldPolicy holdPolicy;
    private final BorrowPolicy borrowPolicy;
    private final RedisLock redisLock;
    private final CatalogInventoryClient catalogInventory;
    private final CatalogRestClient catalogRest;
    private final MembersClient members;
    private final FinesClient fines;
    private final LoanService loanService;
    private final SagaStateStore sagaStore;
    private final OutboxWriter outbox;
    private final AuditService audit;
    private final IdempotencyService idempotency;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final long lockTtlMs;
    private final long lockWaitMs;
    private final boolean expiryEnabled;

    public HoldService(HoldRepository holds, HoldPolicy holdPolicy, BorrowPolicy borrowPolicy,
                       RedisLock redisLock, CatalogInventoryClient catalogInventory,
                       CatalogRestClient catalogRest, MembersClient members, FinesClient fines,
                       LoanService loanService, SagaStateStore sagaStore, OutboxWriter outbox,
                       AuditService audit, IdempotencyService idempotency,
                       TransactionTemplate transactions, Clock clock,
                       @Value("${circulation.holds.lock-ttl-ms:5000}") long lockTtlMs,
                       @Value("${circulation.holds.lock-wait-ms:2000}") long lockWaitMs,
                       @Value("${circulation.holds.expiry-enabled:true}") boolean expiryEnabled) {
        this.holds = holds;
        this.holdPolicy = holdPolicy;
        this.borrowPolicy = borrowPolicy;
        this.redisLock = redisLock;
        this.catalogInventory = catalogInventory;
        this.catalogRest = catalogRest;
        this.members = members;
        this.fines = fines;
        this.loanService = loanService;
        this.sagaStore = sagaStore;
        this.outbox = outbox;
        this.audit = audit;
        this.idempotency = idempotency;
        this.transactions = transactions;
        this.clock = clock;
        this.lockTtlMs = lockTtlMs;
        this.lockWaitMs = lockWaitMs;
        this.expiryEnabled = expiryEnabled;
    }

    public HoldResponse placeHold(UUID bookId, Jwt jwt, String authorizationHeader,
                                  String idempotencyKey) {
        return idempotency.execute("place-hold", JwtRoles.username(jwt), idempotencyKey, 201,
                HoldResponse.class, () -> placeHoldInternal(bookId, jwt, authorizationHeader));
    }

    private HoldResponse placeHoldInternal(UUID bookId, Jwt jwt, String authorizationHeader) {
        MembersClient.MemberProfile member = fetchMember(bearerToken(authorizationHeader));
        if (!"ACTIVE".equals(member.status())) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Member cannot place holds: status is " + member.status() + " (ACTIVE required)");
        }
        CatalogRestClient.BookInfo book = catalogRest.fetchBook(bookId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Book " + bookId + " not found"));
        if (book.availableCopies() != null && book.availableCopies() > 0) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Copies of book " + bookId + " are available; borrow the book instead of placing a hold");
        }
        try {
            return redisLock.withLock(lockKey(bookId), Duration.ofMillis(lockTtlMs),
                    Duration.ofMillis(lockWaitMs), () -> transactions.execute(status -> {
                        if (holds.findActive(bookId, member.id()).isPresent()) {
                            throw new ApiException(HttpStatus.CONFLICT,
                                    "You already have an active hold for this book");
                        }
                        Instant now = nowTruncated();
                        Hold created = holds.insert(UUID.randomUUID(), member.id(), member.username(),
                                bookId, book.title(), book.author(), now);
                        audit.recordHoldChange("hold.placed", created);
                        return HoldResponse.from(created,
                                (int) holds.position(bookId, created.queueSeq()));
                    }));
        } catch (RedisLock.HoldLockException error) {
            log.warn("Could not acquire hold placement lock for book {}: {}", bookId, error.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Hold queue is busy or unavailable; try again");
        }
    }

    public List<HoldResponse> listHolds(Jwt jwt) {
        List<Hold> result = JwtRoles.hasAny(jwt, "librarian", "admin")
                ? holds.findAll()
                : holds.findByMemberUsername(JwtRoles.username(jwt));
        return result.stream().map(this::toResponse).toList();
    }

    public HoldResponse getHold(UUID holdId, Jwt jwt) {
        Hold hold = findHold(holdId);
        assertOwnerOrStaff(hold, jwt);
        return toResponse(hold);
    }

    public LoanResponse collectHold(UUID holdId, Jwt jwt, String authorizationHeader) {
        Hold hold = findHold(holdId);
        assertOwner(hold, jwt);
        if (hold.status() != HoldStatus.READY) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Hold " + holdId + " is not ready for pickup (status " + hold.status() + ")");
        }
        Instant now = clock.instant();
        if (hold.expiresAt() != null && !hold.expiresAt().isAfter(now)) {
            throw new ApiException(HttpStatus.CONFLICT, "Hold " + holdId + " has expired");
        }
        if (hold.copyId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "Hold " + holdId + " has no reserved copy");
        }
        String bearerToken = bearerToken(authorizationHeader);
        MembersClient.MemberProfile member = fetchMember(bearerToken);
        if (!member.id().equals(hold.memberId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only collect your own holds");
        }
        if (!"ACTIVE".equals(member.status())) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Member cannot borrow: status is " + member.status() + " (ACTIVE required)");
        }
        long activeLoans = loanService.countActiveLoans(member.id());
        if (!borrowPolicy.allows((int) activeLoans)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Borrowing blocked: maximum of " + borrowPolicy.maxActiveLoans() + " active loans reached");
        }
        FinesClient.FineSummary fineSummary;
        try {
            fineSummary = fines.fetchSummary(bearerToken);
        } catch (FinesClient.FinesUnavailableException error) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Fines service is unavailable");
        }
        if (fineSummary.totalOutstanding() > 0) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Borrowing blocked: unpaid fines of ₹" + fineSummary.totalOutstanding());
        }

        UUID sagaId = sagaStore.start(hold.bookId());
        sagaStore.memberVerified(sagaId, member.id(), "member " + member.username() + " is ACTIVE");
        sagaStore.copiesReserved(sagaId, hold.copyId(), "hold " + hold.id() + " reserved copy " + hold.copyId());
        try {
            Loan loan = transactions.execute(status -> {
                Hold locked = holds.lockById(hold.id())
                        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                                "Hold " + holdId + " not found"));
                if (locked.status() != HoldStatus.READY) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "Hold " + holdId + " is not ready for pickup (status " + locked.status() + ")");
                }
                Instant collectedAt = nowTruncated();
                Loan created = loanService.createLoan(member.id(), member.username(), locked.bookId(),
                        locked.copyId(), sagaId, locked.bookTitle(), locked.bookAuthor());
                if (holds.markFulfilled(locked.id(), collectedAt, collectedAt) != 1) {
                    throw new ApiException(HttpStatus.CONFLICT, "Hold " + holdId + " could not be collected");
                }
                Hold fulfilled = holds.findById(locked.id()).orElseThrow();
                audit.recordHoldChange("hold.fulfilled", fulfilled);
                return created;
            });
            if (loan == null) {
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not create the loan");
            }
            return LoanResponse.from(loan, sagaStore.findState(sagaId).orElse(null));
        } catch (RuntimeException error) {
            try {
                sagaStore.transition(sagaId, com.microdemo.circulation.domain.BorrowSagaState.FAILED,
                        "hold collection failed: " + error.getMessage());
            } catch (RuntimeException ignored) {
                log.warn("Could not mark hold-collection saga {} FAILED", sagaId);
            }
            throw error;
        }
    }

    /**
     * Promotes the first WAITING hold for a book, if any, to READY by
     * reserving one available copy. Transactional row locking makes concurrent
     * returns/expiry runs safe. Returns empty when there is no waiting hold or
     * Catalog has no copy to reserve.
     */
    public Optional<Hold> promoteNextHold(UUID bookId, Instant now) {
        return transactions.execute(status -> {
            Optional<Hold> next = holds.lockNextWaiting(bookId);
            if (next.isEmpty()) {
                return Optional.empty();
            }
            Hold hold = next.get();
            UUID copyId;
            try {
                List<UUID> reserved = catalogInventory.reserveCopies(bookId, 1);
                if (reserved.isEmpty()) {
                    log.warn("Catalog reserved no copy for hold {} on book {}", hold.id(), bookId);
                    return Optional.empty();
                }
                copyId = reserved.get(0);
            } catch (StatusRuntimeException error) {
                Status grpcStatus = error.getStatus();
                log.warn("Could not reserve copy for hold {} on book {}: {}",
                        hold.id(), bookId,
                        grpcStatus.getDescription() == null ? grpcStatus.getCode() : grpcStatus.getDescription());
                return Optional.empty();
            } catch (RuntimeException error) {
                log.warn("Could not reserve copy for hold {} on book {}: {}", hold.id(), bookId, error.getMessage());
                return Optional.empty();
            }
            try {
                Instant readyAt = now.truncatedTo(ChronoUnit.MICROS);
                Instant expiresAt = holdPolicy.expiresAt(readyAt);
                Instant updatedAt = nowTruncated();
                if (holds.markReady(hold.id(), copyId, readyAt, expiresAt, updatedAt) != 1) {
                    releaseQuietly(bookId, copyId);
                    return Optional.empty();
                }
                Hold ready = holds.findById(hold.id()).orElseThrow();
                outbox.recordHoldEvent("hold.ready", ready);
                return Optional.of(ready);
            } catch (RuntimeException error) {
                releaseQuietly(bookId, copyId);
                throw error;
            }
        });
    }

    public ExpiryRunResponse expireHolds(Instant asOf, Jwt jwt) {
        if (!JwtRoles.hasAny(jwt, "librarian", "admin")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Librarian or admin role required");
        }
        ExpiryResult result = expireReadyHolds(asOf == null ? clock.instant() : asOf);
        return new ExpiryRunResponse(result.expired(), result.ready());
    }

    /**
     * Expires READY holds whose pickup window ended at or before {@code asOf}:
     * releases each reserved copy through Catalog gRPC, marks the hold EXPIRED
     * with an outbox event, then promotes the next WAITING hold for that book.
     */
    public ExpiryResult expireReadyHolds(Instant asOf) {
        Instant now = clock.instant();
        List<Hold> candidates = holds.findExpiredReady(asOf);
        int expired = 0;
        int ready = 0;
        for (Hold candidate : candidates) {
            if (candidate.copyId() == null) {
                log.warn("READY hold {} has no reserved copy; skipping expiry release", candidate.id());
                continue;
            }
            try {
                catalogInventory.releaseCopies(candidate.bookId(), List.of(candidate.copyId()));
            } catch (RuntimeException error) {
                log.warn("Could not release copy {} while expiring hold {}: {}",
                        candidate.copyId(), candidate.id(), error.getMessage());
                continue;
            }
            try {
                Boolean didExpire = transactions.execute(status -> {
                    if (holds.markExpired(candidate.id(), asOf, now) == 0) {
                        return false;
                    }
                    Hold expiredHold = holds.findById(candidate.id()).orElseThrow();
                    outbox.recordHoldEvent("hold.expired", expiredHold);
                    return true;
                });
                if (!Boolean.TRUE.equals(didExpire)) {
                    continue;
                }
                expired++;
                Optional<Hold> next = promoteNextHold(candidate.bookId(), asOf);
                if (next.isPresent()) {
                    ready++;
                }
            } catch (RuntimeException error) {
                log.warn("Could not expire hold {} or promote the next hold: {}",
                        candidate.id(), error.getMessage());
            }
        }
        return new ExpiryResult(expired, ready);
    }

    @Scheduled(fixedDelayString = "${circulation.holds.expiry-poll-interval-ms:60000}")
    public void scheduledExpiry() {
        if (!expiryEnabled) {
            return;
        }
        try {
            ExpiryResult result = expireReadyHolds(clock.instant());
            if (result.expired() > 0 || result.ready() > 0) {
                log.info("Scheduled hold expiry: {} holds expired, {} next holds ready",
                        result.expired(), result.ready());
            }
        } catch (RuntimeException error) {
            log.warn("Scheduled hold expiry failed: {}", error.getMessage());
        }
    }

    private void releaseQuietly(UUID bookId, UUID copyId) {
        try {
            catalogInventory.releaseCopies(bookId, List.of(copyId));
        } catch (RuntimeException error) {
            log.warn("Could not release copy {} for book {} after promotion failure: {}",
                    copyId, bookId, error.getMessage());
        }
    }

    private MembersClient.MemberProfile fetchMember(String token) {
        try {
            return members.fetchMe(token);
        } catch (MembersClient.MemberProfileNotFoundException error) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No member profile is linked to this account");
        } catch (MembersClient.MembersUnavailableException error) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Members service is unavailable");
        }
    }

    private Hold findHold(UUID holdId) {
        return holds.findById(holdId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Hold " + holdId + " not found"));
    }

    private HoldResponse toResponse(Hold hold) {
        if (hold.status() != HoldStatus.WAITING) {
            return HoldResponse.from(hold, null);
        }
        return HoldResponse.from(hold, (int) holds.position(hold.bookId(), hold.queueSeq()));
    }

    private static void assertOwnerOrStaff(Hold hold, Jwt jwt) {
        if (JwtRoles.hasAny(jwt, "librarian", "admin")) {
            return;
        }
        assertOwner(hold, jwt);
    }

    private static void assertOwner(Hold hold, Jwt jwt) {
        String username = JwtRoles.username(jwt);
        if (username == null || !username.equals(hold.memberUsername())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only access your own holds");
        }
    }

    private static String lockKey(UUID bookId) {
        return LOCK_KEY_PREFIX + bookId;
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

    private Instant nowTruncated() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    public record ExpiryResult(int expired, int ready) {
    }
}
