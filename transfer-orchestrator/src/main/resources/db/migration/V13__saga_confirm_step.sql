ALTER TABLE saga_steps DROP CONSTRAINT chk_saga_steps_step;
ALTER TABLE saga_steps
    ADD CONSTRAINT chk_saga_steps_step CHECK (step IN ('RESERVE', 'SCREEN', 'CONFIRM', 'POST', 'RELEASE'));

-- The confirmation wait was written as a second SCREEN/RETRY after the screening deadline, and
-- the sender's answer as a SCREEN/OK carrying SENDER_CONFIRMED: both get their own step.
UPDATE saga_steps s SET step = 'CONFIRM'
WHERE s.step = 'SCREEN' AND s.outcome = 'RETRY'
  AND s.id > (SELECT min(first.id) FROM saga_steps first
              WHERE first.transfer_id = s.transfer_id AND first.step = 'SCREEN' AND first.outcome = 'RETRY');

UPDATE saga_steps SET step = 'CONFIRM'
WHERE step = 'SCREEN' AND outcome = 'OK' AND detail ->> 'verification' = 'SENDER_CONFIRMED';

-- A transfer waits at most once for each kind of answer: the deadline of a wait is found by its key.
CREATE UNIQUE INDEX uq_saga_steps_open_wait ON saga_steps(transfer_id, step) WHERE outcome = 'RETRY';
