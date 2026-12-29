package com.microdemo.fines.service;

import com.microdemo.fines.domain.FineRecord;
import com.microdemo.fines.domain.FineStatus;
import com.microdemo.fines.domain.TrackedLoan;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** JDBC persistence for tracked loans, fines, payments, inbox and delinquency markers. */
@Repository
public class FineRepository {

    private static final String FINE_COLUMNS = """
            id, loan_id, member_id, book_id, copy_id, daily_rate, accrued_days,
            accrued_amount, paid_amount, outstanding, status, created_at, updated_at
            """;

    private final JdbcClient jdbc;

    public FineRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public int markProcessed(UUID eventId, String eventType, Instant now) {
        return jdbc.sql("""
                INSERT INTO processed_event (event_id, event_type, processed_at)
                VALUES (:eventId, :eventType, :now)
                ON CONFLICT (event_id) DO NOTHING
                """)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .param("now", utc(now))
                .update();
    }

    public void insertActiveLoan(TrackedLoan loan, Instant now) {
        jdbc.sql("""
                INSERT INTO active_loan (loan_id, member_id, book_id, copy_id, due_at,
                                         returned_at, status, created_at, updated_at)
                VALUES (:loanId, :memberId, :bookId, :copyId, :dueAt, :returnedAt, :status, :now, :now)
                ON CONFLICT (loan_id) DO NOTHING
                """)
                .param("loanId", loan.loanId())
                .param("memberId", loan.memberId())
                .param("bookId", loan.bookId())
                .param("copyId", loan.copyId())
                .param("dueAt", utc(loan.dueAt()))
                .param("returnedAt", loan.returnedAt() == null ? null : utc(loan.returnedAt()))
                .param("status", loan.status())
                .param("now", utc(now))
                .update();
    }

    public Optional<TrackedLoan> lockTrackedLoan(UUID loanId) {
        return jdbc.sql("""
                SELECT loan_id, member_id, book_id, copy_id, due_at, returned_at, status
                FROM active_loan
                WHERE loan_id = :loanId
                FOR UPDATE
                """)
                .param("loanId", loanId)
                .query(FineRepository::mapLoan)
                .optional();
    }

    public List<TrackedLoan> listActiveLoans() {
        return jdbc.sql("""
                SELECT loan_id, member_id, book_id, copy_id, due_at, returned_at, status
                FROM active_loan
                WHERE status = 'ACTIVE'
                ORDER BY due_at, loan_id
                """)
                .query(FineRepository::mapLoan)
                .list();
    }

    public void markTrackedLoanReturned(UUID loanId, Instant returnedAt, Instant now) {
        jdbc.sql("""
                UPDATE active_loan
                SET status = 'RETURNED', returned_at = :returnedAt, updated_at = :now
                WHERE loan_id = :loanId AND status = 'ACTIVE'
                """)
                .param("returnedAt", utc(returnedAt))
                .param("now", utc(now))
                .param("loanId", loanId)
                .update();
    }

    public Optional<FineRecord> findFineById(UUID fineId) {
        return jdbc.sql("SELECT " + FINE_COLUMNS + " FROM fines WHERE id = :id")
                .param("id", fineId)
                .query(FineRepository::mapFine)
                .optional();
    }

    public Optional<FineRecord> lockFineById(UUID fineId) {
        return jdbc.sql("SELECT " + FINE_COLUMNS + " FROM fines WHERE id = :id FOR UPDATE")
                .param("id", fineId)
                .query(FineRepository::mapFine)
                .optional();
    }

    public Optional<FineRecord> lockFineByLoan(UUID loanId) {
        return jdbc.sql("SELECT " + FINE_COLUMNS + " FROM fines WHERE loan_id = :loanId FOR UPDATE")
                .param("loanId", loanId)
                .query(FineRepository::mapFine)
                .optional();
    }

    public Optional<FineRecord> findFineByLoan(UUID loanId) {
        return jdbc.sql("SELECT " + FINE_COLUMNS + " FROM fines WHERE loan_id = :loanId")
                .param("loanId", loanId)
                .query(FineRepository::mapFine)
                .optional();
    }

    public void insertFine(FineRecord fine) {
        jdbc.sql("""
                INSERT INTO fines (id, loan_id, member_id, book_id, copy_id, daily_rate,
                                   accrued_days, accrued_amount, paid_amount, outstanding,
                                   status, created_at, updated_at)
                VALUES (:id, :loanId, :memberId, :bookId, :copyId, :dailyRate,
                        :accruedDays, :accruedAmount, :paidAmount, :outstanding,
                        :status, :createdAt, :updatedAt)
                """)
                .param("id", fine.id())
                .param("loanId", fine.loanId())
                .param("memberId", fine.memberId())
                .param("bookId", fine.bookId())
                .param("copyId", fine.copyId())
                .param("dailyRate", fine.dailyRate())
                .param("accruedDays", fine.accruedDays())
                .param("accruedAmount", fine.accruedAmount())
                .param("paidAmount", fine.paidAmount())
                .param("outstanding", fine.outstanding())
                .param("status", fine.status().name())
                .param("createdAt", utc(fine.createdAt()))
                .param("updatedAt", utc(fine.updatedAt()))
                .update();
    }

    public void updateFine(FineRecord fine) {
        jdbc.sql("""
                UPDATE fines
                SET accrued_days = :accruedDays,
                    accrued_amount = :accruedAmount,
                    paid_amount = :paidAmount,
                    outstanding = :outstanding,
                    status = :status,
                    updated_at = :updatedAt
                WHERE id = :id
                """)
                .param("accruedDays", fine.accruedDays())
                .param("accruedAmount", fine.accruedAmount())
                .param("paidAmount", fine.paidAmount())
                .param("outstanding", fine.outstanding())
                .param("status", fine.status().name())
                .param("updatedAt", utc(fine.updatedAt()))
                .param("id", fine.id())
                .update();
    }

    public List<FineRecord> findFinesByMember(UUID memberId) {
        return jdbc.sql("SELECT " + FINE_COLUMNS + """
                        FROM fines
                        WHERE member_id = :memberId
                        ORDER BY created_at, id
                        """)
                .param("memberId", memberId)
                .query(FineRepository::mapFine)
                .list();
    }

    public List<FineRecord> findUnpaidFinesByMember(UUID memberId) {
        return jdbc.sql("SELECT " + FINE_COLUMNS + """
                        FROM fines
                        WHERE member_id = :memberId AND outstanding > 0
                        ORDER BY created_at, id
                        """)
                .param("memberId", memberId)
                .query(FineRepository::mapFine)
                .list();
    }

    public List<FineRecord> listAllFines() {
        return jdbc.sql("SELECT " + FINE_COLUMNS + " FROM fines ORDER BY created_at DESC, id")
                .query(FineRepository::mapFine)
                .list();
    }

    public long sumOutstanding(UUID memberId) {
        return jdbc.sql("SELECT COALESCE(SUM(outstanding), 0) FROM fines WHERE member_id = :memberId")
                .param("memberId", memberId)
                .query(Long.class)
                .single();
    }

    public List<UUID> findMembersAboveThreshold(long threshold) {
        return jdbc.sql("""
                SELECT member_id
                FROM fines
                WHERE outstanding > 0
                GROUP BY member_id
                HAVING SUM(outstanding) > :threshold
                ORDER BY member_id
                """)
                .param("threshold", threshold)
                .query(UUID.class)
                .list();
    }

    public void insertPayment(UUID paymentId, UUID fineId, UUID memberId, long amount,
                              String actor, Instant paidAt) {
        jdbc.sql("""
                INSERT INTO payments (id, fine_id, member_id, amount, actor, paid_at)
                VALUES (:id, :fineId, :memberId, :amount, :actor, :paidAt)
                """)
                .param("id", paymentId)
                .param("fineId", fineId)
                .param("memberId", memberId)
                .param("amount", amount)
                .param("actor", actor)
                .param("paidAt", utc(paidAt))
                .update();
    }

    public void upsertDelinquencyMarker(UUID memberId, Instant now) {
        jdbc.sql("""
                INSERT INTO member_delinquency (member_id, notified_at)
                VALUES (:memberId, :now)
                ON CONFLICT (member_id) DO UPDATE SET notified_at = EXCLUDED.notified_at
                """)
                .param("memberId", memberId)
                .param("now", utc(now))
                .update();
    }

    private static TrackedLoan mapLoan(ResultSet rs, int rowNumber) throws SQLException {
        return new TrackedLoan(
                rs.getObject("loan_id", UUID.class),
                rs.getObject("member_id", UUID.class),
                rs.getObject("book_id", UUID.class),
                rs.getObject("copy_id", UUID.class),
                rs.getObject("due_at", OffsetDateTime.class).toInstant(),
                instantOrNull(rs.getObject("returned_at", OffsetDateTime.class)),
                rs.getString("status"));
    }

    private static FineRecord mapFine(ResultSet rs, int rowNumber) throws SQLException {
        return new FineRecord(
                rs.getObject("id", UUID.class),
                rs.getObject("loan_id", UUID.class),
                rs.getObject("member_id", UUID.class),
                rs.getObject("book_id", UUID.class),
                rs.getObject("copy_id", UUID.class),
                rs.getLong("daily_rate"),
                rs.getInt("accrued_days"),
                rs.getLong("accrued_amount"),
                rs.getLong("paid_amount"),
                rs.getLong("outstanding"),
                FineStatus.valueOf(rs.getString("status")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private static Instant instantOrNull(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
