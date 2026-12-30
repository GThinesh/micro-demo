CREATE TABLE audit_record (
    id UUID PRIMARY KEY,
    seq BIGINT NOT NULL UNIQUE,
    event_type VARCHAR(96) NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    actor VARCHAR(255) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    payload TEXT NOT NULL,
    prev_hash CHAR(64) NOT NULL,
    hash CHAR(64) NOT NULL,
    source_event_id VARCHAR(64) UNIQUE,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_audit_record_seq ON audit_record (seq);
CREATE INDEX idx_audit_record_event_type ON audit_record (event_type);
