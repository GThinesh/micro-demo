CREATE TABLE active_loan (
    loan_id UUID PRIMARY KEY,
    member_id UUID NOT NULL,
    book_id UUID NOT NULL,
    copy_id UUID,
    due_at TIMESTAMPTZ NOT NULL,
    returned_at TIMESTAMPTZ,
    status VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE', 'RETURNED')),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_active_loan_status ON active_loan (status);
CREATE INDEX idx_active_loan_member ON active_loan (member_id);

CREATE TABLE fines (
    id UUID PRIMARY KEY,
    loan_id UUID NOT NULL UNIQUE,
    member_id UUID NOT NULL,
    book_id UUID NOT NULL,
    copy_id UUID,
    daily_rate BIGINT NOT NULL CHECK (daily_rate > 0),
    accrued_days INTEGER NOT NULL DEFAULT 0 CHECK (accrued_days >= 0),
    accrued_amount BIGINT NOT NULL DEFAULT 0 CHECK (accrued_amount >= 0),
    paid_amount BIGINT NOT NULL DEFAULT 0 CHECK (paid_amount >= 0),
    outstanding BIGINT NOT NULL DEFAULT 0 CHECK (outstanding >= 0),
    status VARCHAR(16) NOT NULL CHECK (status IN ('UNPAID', 'PAID')),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_fines_member ON fines (member_id);
CREATE INDEX idx_fines_status ON fines (status);

CREATE TABLE payments (
    id UUID PRIMARY KEY,
    fine_id UUID NOT NULL REFERENCES fines (id),
    member_id UUID NOT NULL,
    amount BIGINT NOT NULL CHECK (amount > 0),
    actor VARCHAR(255) NOT NULL,
    paid_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_payments_fine ON payments (fine_id);

CREATE TABLE processed_event (
    event_id UUID PRIMARY KEY,
    event_type VARCHAR(96) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE member_delinquency (
    member_id UUID PRIMARY KEY,
    notified_at TIMESTAMPTZ NOT NULL
);
