CREATE TABLE idempotency_key (
    command VARCHAR(64) NOT NULL,
    actor VARCHAR(120) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    response_status INTEGER NOT NULL,
    response_body TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (command, actor, idempotency_key)
);
