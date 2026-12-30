package com.microdemo.circulation.repository;

import com.microdemo.circulation.domain.Hold;
import com.microdemo.circulation.domain.HoldStatus;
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

/**
 * JDBC persistence for the holds FIFO queue. FIFO order is the database
 * sequence {@code queue_seq}; row locks ({@code FOR UPDATE}) serialize
 * promotion, expiry and collection for a single hold.
 */
@Repository
public class HoldRepository {

    private static final String COLUMNS = """
            id, member_id, member_username, book_id, book_title, book_author, copy_id,
            status, queue_seq, created_at, ready_at, expires_at, collected_at, updated_at
            """;

    private final JdbcClient jdbc;

    public HoldRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Hold insert(UUID id, UUID memberId, String memberUsername, UUID bookId,
                       String bookTitle, String bookAuthor, Instant now) {
        return jdbc.sql("""
                INSERT INTO holds (id, member_id, member_username, book_id, book_title, book_author,
                                   status, created_at, updated_at)
                VALUES (:id, :memberId, :memberUsername, :bookId, :bookTitle, :bookAuthor,
                        'WAITING', :now, :now)
                RETURNING\s""" + COLUMNS)
                .param("id", id)
                .param("memberId", memberId)
                .param("memberUsername", memberUsername)
                .param("bookId", bookId)
                .param("bookTitle", bookTitle)
                .param("bookAuthor", bookAuthor)
                .param("now", utc(now))
                .query(HoldRepository::mapRow)
                .single();
    }

    public Optional<Hold> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds WHERE id = :id")
                .param("id", id)
                .query(HoldRepository::mapRow)
                .optional();
    }

    public List<Hold> findByMemberUsername(String username) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds WHERE member_username = :username "
                        + "ORDER BY queue_seq DESC")
                .param("username", username)
                .query(HoldRepository::mapRow)
                .list();
    }

    public List<Hold> findAll() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds ORDER BY queue_seq DESC")
                .query(HoldRepository::mapRow)
                .list();
    }

    public Optional<Hold> findActive(UUID bookId, UUID memberId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds "
                        + "WHERE book_id = :bookId AND member_id = :memberId "
                        + "AND status IN ('WAITING', 'READY')")
                .param("bookId", bookId)
                .param("memberId", memberId)
                .query(HoldRepository::mapRow)
                .optional();
    }

    public long position(UUID bookId, long queueSeq) {
        return jdbc.sql("""
                SELECT count(*) FROM holds
                WHERE book_id = :bookId AND status = 'WAITING' AND queue_seq <= :queueSeq
                """)
                .param("bookId", bookId)
                .param("queueSeq", queueSeq)
                .query(Long.class)
                .single();
    }

    public Optional<Hold> lockById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(HoldRepository::mapRow)
                .optional();
    }

    public Optional<Hold> lockNextWaiting(UUID bookId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds "
                        + "WHERE book_id = :bookId AND status = 'WAITING' "
                        + "ORDER BY queue_seq LIMIT 1 FOR UPDATE SKIP LOCKED")
                .param("bookId", bookId)
                .query(HoldRepository::mapRow)
                .optional();
    }

    public int markReady(UUID id, UUID copyId, Instant readyAt, Instant expiresAt, Instant now) {
        return jdbc.sql("""
                UPDATE holds
                SET status = 'READY', copy_id = :copyId, ready_at = :readyAt,
                    expires_at = :expiresAt, updated_at = :now
                WHERE id = :id AND status = 'WAITING'
                """)
                .param("copyId", copyId)
                .param("readyAt", utc(readyAt))
                .param("expiresAt", utc(expiresAt))
                .param("now", utc(now))
                .param("id", id)
                .update();
    }

    public int markFulfilled(UUID id, Instant collectedAt, Instant now) {
        return jdbc.sql("""
                UPDATE holds
                SET status = 'FULFILLED', collected_at = :collectedAt, updated_at = :now
                WHERE id = :id AND status = 'READY'
                """)
                .param("collectedAt", utc(collectedAt))
                .param("now", utc(now))
                .param("id", id)
                .update();
    }

    public int markExpired(UUID id, Instant asOf, Instant now) {
        return jdbc.sql("""
                UPDATE holds
                SET status = 'EXPIRED', updated_at = :now
                WHERE id = :id AND status = 'READY' AND expires_at <= :asOf
                """)
                .param("now", utc(now))
                .param("id", id)
                .param("asOf", utc(asOf))
                .update();
    }

    public List<Hold> findExpiredReady(Instant asOf) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds "
                        + "WHERE status = 'READY' AND expires_at <= :asOf "
                        + "ORDER BY expires_at, queue_seq")
                .param("asOf", utc(asOf))
                .query(HoldRepository::mapRow)
                .list();
    }

    private static Hold mapRow(ResultSet rs, int rowNumber) throws SQLException {
        return new Hold(
                rs.getObject("id", UUID.class),
                rs.getObject("member_id", UUID.class),
                rs.getString("member_username"),
                rs.getObject("book_id", UUID.class),
                rs.getString("book_title"),
                rs.getString("book_author"),
                rs.getObject("copy_id", UUID.class),
                HoldStatus.valueOf(rs.getString("status")),
                rs.getLong("queue_seq"),
                instant(rs, "created_at"),
                instant(rs, "ready_at"),
                instant(rs, "expires_at"),
                instant(rs, "collected_at"),
                instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
