CREATE TABLE processed_event (
    event_id VARCHAR(64) PRIMARY KEY,
    event_type VARCHAR(64) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE book_meta (
    book_id UUID PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    author VARCHAR(255) NOT NULL,
    isbn VARCHAR(32) NOT NULL,
    subject VARCHAR(120) NOT NULL,
    description TEXT,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE book_copy (
    book_id UUID NOT NULL,
    copy_id UUID NOT NULL,
    barcode VARCHAR(64),
    available BOOLEAN NOT NULL,
    PRIMARY KEY (book_id, copy_id)
);

CREATE INDEX idx_book_copy_book_id ON book_copy (book_id);

CREATE TABLE rebuild_status (
    id INT PRIMARY KEY CHECK (id = 1),
    state VARCHAR(20) NOT NULL,
    phase VARCHAR(32) NOT NULL,
    total INT NOT NULL DEFAULT 0,
    processed INT NOT NULL DEFAULT 0,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    error TEXT
);

INSERT INTO rebuild_status (id, state, phase, total, processed)
VALUES (1, 'IDLE', 'idle', 0, 0);
