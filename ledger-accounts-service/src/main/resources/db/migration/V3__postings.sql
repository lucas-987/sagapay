-- Append-only: the runtime role is granted neither UPDATE nor DELETE.
CREATE TABLE postings (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    entry_group  UUID NOT NULL,        -- ties the debit and credit of the same operation
    account_id   UUID NOT NULL REFERENCES accounts(id),
    transfer_id  VARCHAR(64) NOT NULL,
    leg          VARCHAR(8) NOT NULL CONSTRAINT chk_postings_leg CHECK (leg IN ('DEBIT', 'CREDIT')),
    amount       NUMERIC(20,4) NOT NULL CHECK (amount > 0),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
