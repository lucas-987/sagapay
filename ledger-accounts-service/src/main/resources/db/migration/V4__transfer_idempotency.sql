CREATE TABLE transfer_idempotency (
    transfer_id  VARCHAR(64) NOT NULL,
    operation    VARCHAR(32) NOT NULL
        CONSTRAINT chk_transfer_idempotency_operation CHECK (operation IN ('RESERVE', 'POST')),
    result_json  TEXT NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (transfer_id, operation)
);
