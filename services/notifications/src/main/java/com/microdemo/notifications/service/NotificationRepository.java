package com.microdemo.notifications.service;

import com.microdemo.notifications.domain.EmailStatus;
import com.microdemo.notifications.domain.NotificationRecord;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class NotificationRepository {

    private static final RowMapper<NotificationRecord> MAPPER = NotificationRepository::map;

    private final JdbcClient jdbc;

    public NotificationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts the event id into the consumer inbox table. Returns false when the
     * event was already processed (duplicate delivery).
     */
    public boolean markProcessed(String eventId, String eventType, Instant now) {
        int inserted = jdbc.sql("""
                        INSERT INTO processed_event (event_id, event_type, processed_at)
                        VALUES (:eventId, :eventType, :processedAt)
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .param("processedAt", utc(now))
                .update();
        return inserted > 0;
    }

    public void insert(NotificationRecord record) {
        jdbc.sql("""
                        INSERT INTO notifications (id, member_id, event_type, title, body, source_event_id,
                                                   email_status, email_attempts, email_error, created_at, read_at)
                        VALUES (:id, :memberId, :eventType, :title, :body, :sourceEventId,
                                :emailStatus, :emailAttempts, :emailError, :createdAt, :readAt)
                        """)
                .param("id", record.id())
                .param("memberId", record.memberId())
                .param("eventType", record.eventType())
                .param("title", record.title())
                .param("body", record.body())
                .param("sourceEventId", record.sourceEventId())
                .param("emailStatus", record.emailStatus().name())
                .param("emailAttempts", record.emailAttempts())
                .param("emailError", record.emailError())
                .param("createdAt", utc(record.createdAt()))
                .param("readAt", record.readAt() == null ? null : utc(record.readAt()))
                .update();
    }

    public Optional<NotificationRecord> findById(UUID id) {
        return jdbc.sql("SELECT * FROM notifications WHERE id = :id")
                .param("id", id)
                .query(MAPPER)
                .optional();
    }

    public List<NotificationRecord> listByMember(UUID memberId) {
        return jdbc.sql("""
                        SELECT * FROM notifications
                        WHERE member_id = :memberId
                        ORDER BY created_at DESC, id DESC
                        """)
                .param("memberId", memberId)
                .query(MAPPER)
                .list();
    }

    public int markRead(UUID id, Instant now) {
        return jdbc.sql("""
                        UPDATE notifications SET read_at = :readAt
                        WHERE id = :id AND read_at IS NULL
                        """)
                .param("id", id)
                .param("readAt", utc(now))
                .update();
    }

    public int markAllRead(UUID memberId, Instant now) {
        return jdbc.sql("""
                        UPDATE notifications SET read_at = :readAt
                        WHERE member_id = :memberId AND read_at IS NULL
                        """)
                .param("memberId", memberId)
                .param("readAt", utc(now))
                .update();
    }

    public void updateEmail(UUID id, EmailStatus status, int attempts, String error) {
        jdbc.sql("""
                        UPDATE notifications
                        SET email_status = :status, email_attempts = :attempts, email_error = :error
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("status", status.name())
                .param("attempts", attempts)
                .param("error", error)
                .update();
    }

    private static NotificationRecord map(ResultSet rs, int rowNum) throws SQLException {
        return new NotificationRecord(
                rs.getObject("id", UUID.class),
                rs.getObject("member_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("title"),
                rs.getString("body"),
                rs.getString("source_event_id"),
                EmailStatus.valueOf(rs.getString("email_status")),
                rs.getInt("email_attempts"),
                rs.getString("email_error"),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("read_at")));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
