CREATE TABLE processed_events (
    event_id      UUID PRIMARY KEY,
    consumer      VARCHAR(64) NOT NULL,
    processed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
