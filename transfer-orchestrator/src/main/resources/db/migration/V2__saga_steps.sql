-- The application writes step and outcome from enums; the constraints stop any other writer, or a
-- value added to an enum without its migration.
CREATE TABLE saga_steps (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transfer_id  UUID NOT NULL REFERENCES transfers(id),
    at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    step         VARCHAR(16) NOT NULL
        CONSTRAINT chk_saga_steps_step CHECK (step IN ('RESERVE', 'SCREEN', 'CONFIRM', 'POST', 'RELEASE')),
    outcome      VARCHAR(16) NOT NULL
        CONSTRAINT chk_saga_steps_outcome CHECK (outcome IN ('OK', 'FAILED', 'RETRY', 'COMPENSATED')),
    detail       JSONB,
    deadline     TIMESTAMPTZ
);

-- Postgres does not index a foreign key, and every saga query reads the latest steps of a transfer.
CREATE INDEX idx_saga_steps_transfer_latest ON saga_steps(transfer_id, id DESC);
CREATE INDEX idx_saga_steps_retry_deadline ON saga_steps(deadline) WHERE outcome = 'RETRY';
-- A transfer waits at most once for each kind of answer: the deadline of a wait is found by its key.
CREATE UNIQUE INDEX uq_saga_steps_open_wait ON saga_steps(transfer_id, step) WHERE outcome = 'RETRY';
