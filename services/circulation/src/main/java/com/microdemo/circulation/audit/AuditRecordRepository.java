package com.microdemo.circulation.audit;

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

/** JDBC persistence for the append-only audit hash chain. */
@Repository
public class AuditRecordRepository {

    private static final long CHAIN_LOCK_KEY = 0x4155444954L;
    private static final String COLUMNS = """
            id, seq, event_type, aggregate_type, aggregate_id, actor, occurred_at,
            payload, prev_hash, hash, source_event_id, created_at
            """;

    private final JdbcClient jdbc;

    public AuditRecordRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Transaction-scoped advisory lock serializing chain appends. */
    public void lockChain() {
        jdbc.sql("SELECT pg_advisory_xact_lock(:key)")
                .param("key", CHAIN_LOCK_KEY)
                .query()
                .singleRow();
    }

    public Optional<AuditRecord> latest() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM audit_record ORDER BY seq DESC LIMIT 1")
                .query(AuditRecordRepository::mapRow)
                .optional();
    }

    public Optional<AuditRecord> findBySourceEventId(String sourceEventId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM audit_record WHERE source_event_id = :sourceEventId")
                .param("sourceEventId", sourceEventId)
                .query(AuditRecordRepository::mapRow)
                .optional();
    }

    public List<AuditRecord> findAllAscending() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM audit_record ORDER BY seq")
                .query(AuditRecordRepository::mapRow)
                .list();
    }

    public List<AuditRecord> findNewestFirst(int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM audit_record ORDER BY seq DESC LIMIT :limit")
                .param("limit", limit)
                .query(AuditRecordRepository::mapRow)
                .list();
    }

    public void insert(AuditRecord record) {
        jdbc.sql("""
                INSERT INTO audit_record (id, seq, event_type, aggregate_type, aggregate_id, actor,
                                          occurred_at, payload, prev_hash, hash, source_event_id, created_at)
                VALUES (:id, :seq, :eventType, :aggregateType, :aggregateId, :actor,
                        :occurredAt, :payload, :prevHash, :hash, :sourceEventId, :createdAt)
                """)
                .param("id", record.id())
                .param("seq", record.seq())
                .param("eventType", record.eventType())
                .param("aggregateType", record.aggregateType())
                .param("aggregateId", record.aggregateId())
                .param("actor", record.actor())
                .param("occurredAt", utc(record.occurredAt()))
                .param("payload", record.payload())
                .param("prevHash", record.prevHash())
                .param("hash", record.hash())
                .param("sourceEventId", record.sourceEventId())
                .param("createdAt", utc(record.createdAt()))
                .update();
    }

    private static AuditRecord mapRow(ResultSet rs, int rowNumber) throws SQLException {
        return new AuditRecord(
                rs.getObject("id", UUID.class),
                rs.getLong("seq"),
                rs.getString("event_type"),
                rs.getString("aggregate_type"),
                rs.getObject("aggregate_id", UUID.class),
                rs.getString("actor"),
                instant(rs, "occurred_at"),
                rs.getString("payload"),
                rs.getString("prev_hash"),
                rs.getString("hash"),
                rs.getString("source_event_id"),
                instant(rs, "created_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
