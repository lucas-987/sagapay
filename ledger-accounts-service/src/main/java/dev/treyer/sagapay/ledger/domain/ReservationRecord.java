package dev.treyer.sagapay.ledger.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** What a transfer asked to reserve and what it was answered, so that a replay gets that answer. */
public record ReservationRecord(
        String transferId, UUID fromAccountId, UUID toAccountId, BigDecimal amount, ReservationResult result) {

    public boolean isSameRequest(UUID fromAccountId, UUID toAccountId, BigDecimal amount) {
        return fromAccountId.equals(this.fromAccountId)
                && toAccountId.equals(this.toAccountId)
                && amount.compareTo(this.amount) == 0;
    }
}
