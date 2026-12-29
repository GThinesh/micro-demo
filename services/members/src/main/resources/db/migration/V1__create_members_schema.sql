CREATE TABLE members (
    id UUID PRIMARY KEY,
    username VARCHAR(120) NOT NULL UNIQUE,
    display_name VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELINQUENT')),
    pii_wrapped_key TEXT NOT NULL,
    email_ciphertext TEXT NOT NULL,
    phone_ciphertext TEXT NOT NULL,
    address_ciphertext TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_members_status ON members (status);
