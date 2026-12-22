package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

/** Releasing keeps no record: its conditional status update makes it idempotent. */
enum LedgerOperation {
    RESERVE,
    POST
}
