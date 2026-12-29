CREATE TABLE processed_event (
    event_id VARCHAR(64) PRIMARY KEY,
    event_type VARCHAR(64) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE notifications (
    id UUID PRIMARY KEY,
    member_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    title VARCHAR(255) NOT NULL,
    body TEXT NOT NULL,
    source_event_id VARCHAR(64) NOT NULL UNIQUE,
    email_status VARCHAR(16) NOT NULL CHECK (email_status IN ('PENDING', 'SENT', 'FAILED')),
    email_attempts INTEGER NOT NULL DEFAULT 0 CHECK (email_attempts >= 0),
    email_error TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    read_at TIMESTAMPTZ
);

CREATE INDEX idx_notifications_member_created ON notifications (member_id, created_at DESC);
CREATE INDEX idx_notifications_member_unread ON notifications (member_id) WHERE read_at IS NULL;
