package dev.treyer.sagapay.ledger.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** What a transfer posted, so that a replay is answered without posting again. */
public record PostingRecord(String transferId, UUID fromAccountId, UUID toAccountId, BigDecimal amount) {

    public boolean isSameRequest(UUID fromAccountId, UUID toAccountId, BigDecimal amount) {
        return fromAccountId.equals(this.fromAccountId)
                && toAccountId.equals(this.toAccountId)
                && amount.compareTo(this.amount) == 0;
    }
}
