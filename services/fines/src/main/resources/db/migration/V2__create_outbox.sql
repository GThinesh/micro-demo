CREATE TABLE outbox (
    id UUID PRIMARY KEY,
    topic VARCHAR(128) NOT NULL,
    event_type VARCHAR(96) NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    payload TEXT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    actor VARCHAR(255) NOT NULL,
    correlation_id VARCHAR(128) NOT NULL,
    traceparent VARCHAR(128) NOT NULL,
    schema_version INTEGER NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    published_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_fines_outbox_unpublished ON outbox (occurred_at) WHERE published_at IS NULL;
