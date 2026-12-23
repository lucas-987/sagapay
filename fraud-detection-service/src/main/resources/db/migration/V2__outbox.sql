CREATE TABLE outbox (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_type  TEXT NOT NULL,
    aggregate_id    UUID NOT NULL,
    event_type      TEXT NOT NULL,
    payload         JSONB NOT NULL,
    -- The trace the result was written in, as a W3C traceparent; null when it was written in none.
    traceparent     VARCHAR(55)
        CONSTRAINT chk_outbox_traceparent CHECK (traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$'),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at    TIMESTAMPTZ
);
CREATE INDEX idx_outbox_unpublished ON outbox(created_at) WHERE published_at IS NULL;

-- A key stays here until an operator repairs its row and deletes the entry: the application role
-- has no DELETE, because publishing around a row that failed would break the order of the key.
CREATE TABLE outbox_quarantine (
    aggregate_id    UUID PRIMARY KEY,
    outbox_id       UUID NOT NULL REFERENCES outbox(id),
    reason          TEXT NOT NULL,
    quarantined_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
