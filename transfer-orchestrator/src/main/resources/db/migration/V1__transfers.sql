CREATE TABLE transfers (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key         UUID NOT NULL,
    sender_id               UUID NOT NULL,
    sender_account_id       UUID NOT NULL,
    recipient_id            UUID NOT NULL,
    recipient_account_id    UUID NOT NULL,
    amount                  NUMERIC(20,4) NOT NULL CHECK (amount > 0),
    currency                CHAR(3) NOT NULL,
    note                    VARCHAR(200),
    status                  TEXT NOT NULL DEFAULT 'INITIATED'
        CONSTRAINT chk_transfers_status CHECK (status IN (
            'INITIATED', 'SCREENING', 'BLOCKED', 'CLEARED', 'POSTED', 'FAILED')),
    failure_reason          VARCHAR(64)
        CONSTRAINT chk_transfers_failure_reason CHECK (failure_reason IN (
            'INSUFFICIENT_FUNDS', 'RESERVE_REJECTED', 'POST_REJECTED',
            'SCREENING_TIMEOUT', 'VERIFICATION_EXPIRED')),
    reservation_id          UUID,
    -- The ledger's own date, not a copy of its setting: the confirmation deadline must never outlive it.
    reservation_expires_at  TIMESTAMPTZ,
    -- A partial index cannot read saga_steps, so the pending release has to live on the transfer.
    release_pending         BOOLEAN NOT NULL DEFAULT false,
    fraud_score             NUMERIC(5,4) CONSTRAINT chk_transfers_fraud_score CHECK (fraud_score BETWEEN 0 AND 1),
    fraud_reasons           TEXT[],
    -- The status cannot stand in for it: a confirmed transfer ends CLEARED whatever fraud decided.
    fraud_decision          TEXT CONSTRAINT chk_transfers_fraud_decision CHECK (fraud_decision IN ('CLEARED', 'FLAGGED')),
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_transfer_idem UNIQUE (sender_id, idempotency_key)
);

-- The sweeps only look for transfers still in flight, a small part of a table that keeps growing.
CREATE INDEX idx_transfers_in_flight ON transfers(status, updated_at)
    WHERE status IN ('INITIATED', 'SCREENING', 'BLOCKED', 'CLEARED');
-- Failed transfers pile up while pending releases stay rare: the search stays off the history.
CREATE INDEX idx_transfers_release_pending ON transfers(updated_at, id) WHERE release_pending;
