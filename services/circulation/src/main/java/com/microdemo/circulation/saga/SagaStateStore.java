package com.microdemo.circulation.saga;

import com.microdemo.circulation.domain.BorrowSagaState;
import com.microdemo.circulation.domain.BorrowSagaStateMachine;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persists the borrow saga's current state and every transition. Writes take
 * part in the caller's transaction when one exists (so loan creation and the
 * final saga transitions commit or roll back atomically) and otherwise commit
 * per step. The saga row is locked FOR UPDATE to validate optimistic steps.
 */
@Repository
public class SagaStateStore {

    private final JdbcClient jdbc;
    private final Clock clock;

    public SagaStateStore(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public UUID start(UUID bookId) {
        Instant now = clock.instant();
        UUID sagaId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO borrow_saga (id, book_id, state, created_at, updated_at)
                VALUES (:id, :bookId, :state, :now, :now)
                """)
                .param("id", sagaId)
                .param("bookId", bookId)
                .param("state", BorrowSagaState.STARTED.name())
                .param("now", utc(now))
                .update();
        insertTransition(sagaId, null, BorrowSagaState.STARTED, "borrow saga started", now);
        return sagaId;
    }

    @Transactional
    public void memberVerified(UUID sagaId, UUID memberId, String reason) {
        Instant now = clock.instant();
        BorrowSagaState current = lockState(sagaId);
        BorrowSagaStateMachine.transition(current, BorrowSagaState.MEMBER_VERIFIED);
        jdbc.sql("""
                UPDATE borrow_saga
                SET state = :state, member_id = :memberId, updated_at = :now
                WHERE id = :id
                """)
                .param("state", BorrowSagaState.MEMBER_VERIFIED.name())
                .param("memberId", memberId)
                .param("now", utc(now))
                .param("id", sagaId)
                .update();
        insertTransition(sagaId, current, BorrowSagaState.MEMBER_VERIFIED, reason, now);
    }

    @Transactional
    public void copiesReserved(UUID sagaId, UUID copyId, String reason) {
        Instant now = clock.instant();
        BorrowSagaState current = lockState(sagaId);
        BorrowSagaStateMachine.transition(current, BorrowSagaState.COPIES_RESERVED);
        jdbc.sql("""
                UPDATE borrow_saga
                SET state = :state, copy_id = :copyId, updated_at = :now
                WHERE id = :id
                """)
                .param("state", BorrowSagaState.COPIES_RESERVED.name())
                .param("copyId", copyId)
                .param("now", utc(now))
                .param("id", sagaId)
                .update();
        insertTransition(sagaId, current, BorrowSagaState.COPIES_RESERVED, reason, now);
    }

    @Transactional
    public BorrowSagaState transition(UUID sagaId, BorrowSagaState target, String reason) {
        Instant now = clock.instant();
        BorrowSagaState current = lockState(sagaId);
        BorrowSagaStateMachine.transition(current, target);
        updateState(sagaId, target, reason, now);
        insertTransition(sagaId, current, target, reason, now);
        return target;
    }

    /**
     * Joins the loan-creation transaction so the loan row, its outbox event and
     * the LOAN_CREATED -> COMPLETED transitions commit together.
     */
    @Transactional
    public void markLoanCreatedAndCompleted(UUID sagaId, UUID loanId) {
        Instant now = clock.instant();
        BorrowSagaState current = lockState(sagaId);
        BorrowSagaStateMachine.transition(current, BorrowSagaState.LOAN_CREATED);
        jdbc.sql("""
                UPDATE borrow_saga
                SET state = :state, loan_id = :loanId, updated_at = :now
                WHERE id = :id
                """)
                .param("state", BorrowSagaState.LOAN_CREATED.name())
                .param("loanId", loanId)
                .param("now", utc(now))
                .param("id", sagaId)
                .update();
        insertTransition(sagaId, current, BorrowSagaState.LOAN_CREATED,
                "loan " + loanId + " created", now);

        BorrowSagaStateMachine.transition(BorrowSagaState.LOAN_CREATED, BorrowSagaState.COMPLETED);
        updateState(sagaId, BorrowSagaState.COMPLETED, null, now);
        insertTransition(sagaId, BorrowSagaState.LOAN_CREATED, BorrowSagaState.COMPLETED,
                "borrow saga completed", now);
    }

    @Transactional(readOnly = true)
    public Optional<BorrowSagaState> findState(UUID sagaId) {
        return jdbc.sql("SELECT state FROM borrow_saga WHERE id = :id")
                .param("id", sagaId)
                .query((rs, rowNum) -> BorrowSagaState.valueOf(rs.getString("state")))
                .optional();
    }

    @Transactional(readOnly = true)
    public Optional<SagaRecord> find(UUID sagaId) {
        Optional<SagaRow> row = jdbc.sql("""
                SELECT id, loan_id, member_id, book_id, copy_id, state, failure_reason,
                       created_at, updated_at
                FROM borrow_saga
                WHERE id = :id
                """)
                .param("id", sagaId)
                .query(SagaStateStore::mapRow)
                .optional();
        if (row.isEmpty()) {
            return Optional.empty();
        }
        List<SagaTransitionRecord> transitions = jdbc.sql("""
                SELECT from_state, to_state, reason, occurred_at
                FROM saga_transition
                WHERE saga_id = :sagaId
                ORDER BY id
                """)
                .param("sagaId", sagaId)
                .query((rs, rowNum) -> new SagaTransitionRecord(
                        parseState(rs.getString("from_state")),
                        BorrowSagaState.valueOf(rs.getString("to_state")),
                        rs.getString("reason"),
                        rs.getObject("occurred_at", OffsetDateTime.class).toInstant()))
                .list();
        SagaRow value = row.get();
        return Optional.of(new SagaRecord(
                value.id(), value.loanId(), value.memberId(), value.bookId(), value.copyId(),
                value.state(), value.failureReason(), value.createdAt(), value.updatedAt(), transitions));
    }

    private BorrowSagaState lockState(UUID sagaId) {
        return jdbc.sql("SELECT state FROM borrow_saga WHERE id = :id FOR UPDATE")
                .param("id", sagaId)
                .query((rs, rowNum) -> BorrowSagaState.valueOf(rs.getString("state")))
                .optional()
                .orElseThrow(() -> new IllegalStateException("Borrow saga " + sagaId + " not found"));
    }

    private void updateState(UUID sagaId, BorrowSagaState state, String reason, Instant now) {
        String failureReason = (state == BorrowSagaState.FAILED
                || state == BorrowSagaState.COMPENSATING
                || state == BorrowSagaState.COMPENSATED) ? reason : null;
        jdbc.sql("""
                UPDATE borrow_saga
                SET state = :state,
                    updated_at = :now,
                    failure_reason = COALESCE(failure_reason, :failureReason)
                WHERE id = :id
                """)
                .param("state", state.name())
                .param("now", utc(now))
                .param("failureReason", failureReason)
                .param("id", sagaId)
                .update();
    }

    private void insertTransition(UUID sagaId, BorrowSagaState from, BorrowSagaState to,
                                  String reason, Instant now) {
        jdbc.sql("""
                INSERT INTO saga_transition (saga_id, from_state, to_state, reason, occurred_at)
                VALUES (:sagaId, :fromState, :toState, :reason, :occurredAt)
                """)
                .param("sagaId", sagaId)
                .param("fromState", from == null ? null : from.name())
                .param("toState", to.name())
                .param("reason", reason)
                .param("occurredAt", utc(now))
                .update();
    }

    private static SagaRow mapRow(ResultSet rs, int rowNumber) throws SQLException {
        return new SagaRow(
                rs.getObject("id", UUID.class),
                rs.getObject("loan_id", UUID.class),
                rs.getObject("member_id", UUID.class),
                rs.getObject("book_id", UUID.class),
                rs.getObject("copy_id", UUID.class),
                BorrowSagaState.valueOf(rs.getString("state")),
                rs.getString("failure_reason"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private static BorrowSagaState parseState(String value) {
        return value == null ? null : BorrowSagaState.valueOf(value);
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record SagaRow(
            UUID id,
            UUID loanId,
            UUID memberId,
            UUID bookId,
            UUID copyId,
            BorrowSagaState state,
            String failureReason,
            Instant createdAt,
            Instant updatedAt) {
    }
}
