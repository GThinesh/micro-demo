CREATE TABLE holds (
    id UUID PRIMARY KEY,
    member_id UUID NOT NULL,
    member_username VARCHAR(120) NOT NULL,
    book_id UUID NOT NULL,
    book_title VARCHAR(255),
    book_author VARCHAR(255),
    copy_id UUID,
    status VARCHAR(16) NOT NULL CHECK (status IN ('WAITING', 'READY', 'FULFILLED', 'EXPIRED')),
    queue_seq BIGSERIAL NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    ready_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ,
    collected_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_holds_book_status_seq ON holds (book_id, status, queue_seq);
CREATE INDEX idx_holds_member_username ON holds (member_username);
CREATE INDEX idx_holds_ready_expires ON holds (expires_at) WHERE status = 'READY';
CREATE UNIQUE INDEX uq_holds_active_member_book
    ON holds (book_id, member_id)
    WHERE status IN ('WAITING', 'READY');
