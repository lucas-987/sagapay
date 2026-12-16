package dev.treyer.sagapay.ledger.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** A {@code transferId} replayed with different parameters than the original call. */
public class TransferIdempotencyConflictException extends RuntimeException {
    public TransferIdempotencyConflictException(
            String transferId, UUID fromAccountId, UUID toAccountId, BigDecimal amount) {
        super("transferId " + transferId + " already used with different parameters than account " + fromAccountId
                + " / recipient " + toAccountId + " / amount " + amount);
    }
}
