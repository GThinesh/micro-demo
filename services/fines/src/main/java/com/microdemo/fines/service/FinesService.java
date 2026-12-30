package com.microdemo.fines.service;

import com.microdemo.fines.api.AccrualRunResponse;
import com.microdemo.fines.api.ApiException;
import com.microdemo.fines.api.FineResponse;
import com.microdemo.fines.api.FineSummaryResponse;
import com.microdemo.fines.api.MemberFinesResponse;
import com.microdemo.fines.config.JwtRoles;
import com.microdemo.fines.domain.FinePolicy;
import com.microdemo.fines.domain.FineRecord;
import com.microdemo.fines.domain.TrackedLoan;
import com.microdemo.fines.events.CirculationEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Fine accrual, payment and delinquency orchestration. Accrual is driven by a
 * scheduled job over active loans and by circulation.events for return-time
 * final accrual; both paths are idempotent per loan and day.
 */
@Service
public class FinesService {

    private static final Logger log = LoggerFactory.getLogger(FinesService.class);

    private final FineRepository repository;
    private final FineLedgerService ledger;
    private final MembersClient members;
    private final IdempotencyService idempotency;
    private final FinePolicy policy;
    private final Clock clock;
    private final boolean accrualEnabled;

    public FinesService(FineRepository repository, FineLedgerService ledger, MembersClient members,
                        IdempotencyService idempotency, FinePolicy policy, Clock clock,
                        @Value("${fines.accrual.enabled:true}") boolean accrualEnabled) {
        this.repository = repository;
        this.ledger = ledger;
        this.members = members;
        this.idempotency = idempotency;
        this.policy = policy;
        this.clock = clock;
        this.accrualEnabled = accrualEnabled;
    }

    @Scheduled(fixedDelayString = "${fines.accrual.interval-ms:60000}")
    public void scheduledAccrual() {
        if (!accrualEnabled) {
            return;
        }
        try {
            AccrualRunResponse result = accrueActiveLoans(clock.instant());
            if (result.finesAccrued() > 0) {
                log.info("Scheduled accrual: {} fines accrued, ₹{} added, {} new delinquent members",
                        result.finesAccrued(), result.totalAccrued(), result.delinquentMembers().size());
            }
        } catch (RuntimeException error) {
            log.warn("Scheduled fine accrual failed; will retry on the next tick: {}", error.getMessage());
        }
    }

    public AccrualRunResponse accrueActiveLoans(Instant asOf) {
        Instant normalized = asOf.truncatedTo(ChronoUnit.MICROS);
        List<TrackedLoan> activeLoans = repository.listActiveLoans();
        int finesAccrued = 0;
        long totalAccrued = 0;
        Set<UUID> memberIds = new LinkedHashSet<>();
        for (TrackedLoan loan : activeLoans) {
            AccrualOutcome outcome = ledger.accrueLoan(loan.loanId(), normalized);
            if (outcome != null && outcome.changed()) {
                finesAccrued++;
                totalAccrued += outcome.amountAdded();
                memberIds.add(outcome.memberId());
            }
        }
        memberIds.addAll(repository.findMembersAboveThreshold(policy.delinquencyThreshold()));
        List<String> delinquentMembers = new ArrayList<>();
        for (UUID memberId : memberIds) {
            if (evaluateDelinquency(memberId)) {
                delinquentMembers.add(memberId.toString());
            }
        }
        return new AccrualRunResponse(normalized, activeLoans.size(), finesAccrued,
                totalAccrued, delinquentMembers);
    }

    public void handleCirculationEvent(CirculationEvent event) {
        if (event == null || event.eventType() == null) {
            return;
        }
        switch (event.eventType()) {
            case "loan.borrowed" -> ledger.recordBorrowed(event);
            case "loan.returned" -> {
                AccrualOutcome outcome = ledger.recordReturned(event);
                if (outcome != null && outcome.changed()) {
                    evaluateDelinquency(outcome.memberId());
                }
            }
            default -> log.debug("Ignoring circulation event type {}", event.eventType());
        }
    }

    private boolean evaluateDelinquency(UUID memberId) {
        long outstanding = repository.sumOutstanding(memberId);
        if (!policy.isDelinquent(outstanding)) {
            return false;
        }
        MembersClient.InternalDelinquency result;
        try {
            result = members.markDelinquent(memberId);
        } catch (MembersClient.MemberNotFoundException error) {
            log.warn("Cannot mark unknown member {} delinquent: {}", memberId, error.getMessage());
            return false;
        } catch (MembersClient.MembersUnavailableException error) {
            log.warn("Could not mark member {} delinquent; retrying on next accrual: {}",
                    memberId, error.getMessage());
            return false;
        }
        if (!"DELINQUENT".equals(result.status())) {
            log.info("Member {} has {} unpaid but status is {}; delinquency deferred",
                    memberId, outstanding, result.status());
            return false;
        }
        if (!result.changed()) {
            // Members already reports DELINQUENT (idempotent repeat or still delinquent).
            return false;
        }
        FineRecord trigger = repository.findUnpaidFinesByMember(memberId).stream().findFirst().orElse(null);
        if (trigger == null) {
            return false;
        }
        ledger.recordDelinquencyNotice(memberId, trigger, outstanding,
                clock.instant().truncatedTo(ChronoUnit.MICROS));
        log.info("Member {} marked DELINQUENT by Members for unpaid balance ₹{}", memberId, outstanding);
        return true;
    }

    public MemberFinesResponse getMemberFines(Jwt jwt) {
        MembersClient.MemberProfile member = resolveMember(jwt);
        List<FineRecord> fines = repository.findFinesByMember(member.id());
        long totalOutstanding = fines.stream().mapToLong(FineRecord::outstanding).sum();
        return new MemberFinesResponse(
                member.id(),
                fines.stream().map(FineResponse::from).toList(),
                totalOutstanding,
                policy.currency(),
                policy.dailyRate(),
                policy.delinquencyThreshold(),
                policy.isDelinquent(totalOutstanding));
    }

    public FineSummaryResponse getMemberSummary(Jwt jwt) {
        MembersClient.MemberProfile member = resolveMember(jwt);
        long totalOutstanding = repository.sumOutstanding(member.id());
        return new FineSummaryResponse(totalOutstanding, policy.currency(),
                policy.delinquencyThreshold(), policy.isDelinquent(totalOutstanding));
    }

    public List<FineResponse> listAllFines(Jwt jwt) {
        if (!JwtRoles.hasAny(jwt, "librarian", "admin")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Librarian or admin access is required");
        }
        return repository.listAllFines().stream().map(FineResponse::from).toList();
    }

    public FineResponse getFine(UUID fineId, Jwt jwt) {
        FineRecord fine = repository.findFineById(fineId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Fine " + fineId + " not found"));
        assertOwnerOrStaff(fine, jwt);
        return FineResponse.from(fine);
    }

    public FineResponse payFine(UUID fineId, Jwt jwt, String idempotencyKey) {
        return idempotency.execute("pay-fine:" + fineId, actor(jwt), idempotencyKey, 200,
                FineResponse.class, () -> payFineInternal(fineId, jwt));
    }

    private FineResponse payFineInternal(UUID fineId, Jwt jwt) {
        FineRecord fine = repository.findFineById(fineId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Fine " + fineId + " not found"));
        assertOwnerOrStaff(fine, jwt);
        FineRecord paid = ledger.payFine(fineId, actor(jwt));
        return FineResponse.from(paid);
    }

    private void assertOwnerOrStaff(FineRecord fine, Jwt jwt) {
        if (JwtRoles.hasAny(jwt, "librarian", "admin")) {
            return;
        }
        MembersClient.MemberProfile member = resolveMember(jwt);
        if (!fine.memberId().equals(member.id())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only access your own fines");
        }
    }

    private MembersClient.MemberProfile resolveMember(Jwt jwt) {
        String username = JwtRoles.username(jwt);
        if (username == null || username.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "The token carries no username");
        }
        try {
            return members.fetchIdentity(username);
        } catch (MembersClient.MemberProfileNotFoundException error) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No member profile is linked to this account");
        } catch (MembersClient.MembersUnavailableException error) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Members service is unavailable");
        }
    }

    private static String actor(Jwt jwt) {
        String username = JwtRoles.username(jwt);
        return username == null || username.isBlank() ? "system" : username;
    }
}
