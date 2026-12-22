CREATE TABLE reservations (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id     UUID NOT NULL REFERENCES accounts(id),
    to_account_id  UUID NOT NULL,
    transfer_id    VARCHAR(64) NOT NULL,
    amount         NUMERIC(20,4) NOT NULL CHECK (amount > 0),
    status         VARCHAR(16) NOT NULL DEFAULT 'ACTIVE'
        CONSTRAINT chk_reservations_status CHECK (status IN ('ACTIVE', 'CONSUMED', 'RELEASED', 'EXPIRED')),
    expires_at     TIMESTAMPTZ NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_reservations_account_active ON reservations(account_id) WHERE status = 'ACTIVE';
