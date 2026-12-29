CREATE TABLE loans (
    id UUID PRIMARY KEY,
    member_id UUID NOT NULL,
    member_username VARCHAR(120) NOT NULL,
    book_id UUID NOT NULL,
    copy_id UUID NOT NULL,
    book_title VARCHAR(255),
    book_author VARCHAR(255),
    borrowed_at TIMESTAMPTZ NOT NULL,
    due_at TIMESTAMPTZ NOT NULL,
    returned_at TIMESTAMPTZ,
    status VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE', 'RETURNED')),
    saga_id UUID NOT NULL
);

CREATE INDEX idx_loans_member_username ON loans (member_username);
CREATE INDEX idx_loans_status ON loans (status);
CREATE INDEX idx_loans_saga_id ON loans (saga_id);

CREATE TABLE borrow_saga (
    id UUID PRIMARY KEY,
    loan_id UUID REFERENCES loans (id),
    member_id UUID,
    book_id UUID NOT NULL,
    copy_id UUID,
    state VARCHAR(32) NOT NULL CHECK (state IN (
        'STARTED', 'MEMBER_VERIFIED', 'COPIES_RESERVED', 'LOAN_CREATED', 'COMPLETED',
        'FAILED', 'COMPENSATING', 'COMPENSATED')),
    failure_reason TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_borrow_saga_loan_id ON borrow_saga (loan_id);

CREATE TABLE saga_transition (
    id BIGSERIAL PRIMARY KEY,
    saga_id UUID NOT NULL REFERENCES borrow_saga (id) ON DELETE CASCADE,
    from_state VARCHAR(32),
    to_state VARCHAR(32) NOT NULL,
    reason TEXT,
    occurred_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_saga_transition_saga_id ON saga_transition (saga_id, id);
