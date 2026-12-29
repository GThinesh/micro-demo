package com.microdemo.fines.events;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Repository
public class OutboxRepository {

    private static final String INSERT_SQL = """
            INSERT INTO outbox (id, topic, event_type, aggregate_type, aggregate_id, payload,
                                occurred_at, actor, correlation_id, traceparent, schema_version)
            VALUES (:id, :topic, :eventType, :aggregateType, :aggregateId, :payload,
                    :occurredAt, :actor, :correlationId, :traceparent, :schemaVersion)
            """;

    private static final String SELECT_UNPUBLISHED_SQL = """
            SELECT id, topic, event_type, aggregate_type, aggregate_id, payload,
                   occurred_at, actor, correlation_id, traceparent, schema_version,
                   attempts, last_error, published_at
            FROM outbox
            WHERE published_at IS NULL
            ORDER BY occurred_at, id
            LIMIT :limit
            """;

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(OutboxEvent event) {
        jdbc.sql(INSERT_SQL)
                .param("id", event.id())
                .param("topic", event.topic())
                .param("eventType", event.eventType())
                .param("aggregateType", event.aggregateType())
                .param("aggregateId", event.aggregateId())
                .param("payload", event.payloadJson())
                .param("occurredAt", OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                .param("actor", event.actor())
                .param("correlationId", event.correlationId())
                .param("traceparent", event.traceparent())
                .param("schemaVersion", event.schemaVersion())
                .update();
    }

    public List<OutboxEvent> findUnpublished(int limit) {
        return jdbc.sql(SELECT_UNPUBLISHED_SQL)
                .param("limit", limit)
                .query(OutboxRepository::mapRow)
                .list();
    }

    public void markPublished(UUID id, Instant publishedAt) {
        jdbc.sql("""
                UPDATE outbox
                SET published_at = :publishedAt, attempts = attempts + 1, last_error = NULL
                WHERE id = :id AND published_at IS NULL
                """)
                .param("publishedAt", OffsetDateTime.ofInstant(publishedAt, ZoneOffset.UTC))
                .param("id", id)
                .update();
    }

    public void markFailed(UUID id, String error) {
        jdbc.sql("""
                UPDATE outbox
                SET attempts = attempts + 1, last_error = :error
                WHERE id = :id AND published_at IS NULL
                """)
                .param("error", error)
                .param("id", id)
                .update();
    }

    public long countUnpublished() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL")
                .query(Long.class)
                .single();
    }

    private static OutboxEvent mapRow(ResultSet rs, int rowNumber) throws SQLException {
        OffsetDateTime publishedAt = rs.getObject("published_at", OffsetDateTime.class);
        return new OutboxEvent(
                rs.getObject("id", UUID.class),
                rs.getString("topic"),
                rs.getString("event_type"),
                rs.getString("aggregate_type"),
                rs.getObject("aggregate_id", UUID.class),
                rs.getString("payload"),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                rs.getString("actor"),
                rs.getString("correlation_id"),
                rs.getString("traceparent"),
                rs.getInt("schema_version"),
                rs.getInt("attempts"),
                rs.getString("last_error"),
                publishedAt == null ? null : publishedAt.toInstant());
    }
}
