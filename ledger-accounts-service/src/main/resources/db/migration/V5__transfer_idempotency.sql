-- Named like the class that reads and writes it: its key is the transfer's id.
ALTER TABLE ledger_idempotency RENAME TO transfer_idempotency;
ALTER INDEX ledger_idempotency_pkey RENAME TO transfer_idempotency_pkey;
