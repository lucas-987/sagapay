-- The trace a result was written in, as a W3C traceparent; null when it was written in none.
ALTER TABLE outbox DROP COLUMN headers;
ALTER TABLE outbox ADD COLUMN traceparent VARCHAR(55)
    CONSTRAINT chk_outbox_traceparent CHECK (traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
