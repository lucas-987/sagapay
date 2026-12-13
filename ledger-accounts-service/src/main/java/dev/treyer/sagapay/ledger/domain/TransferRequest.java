package dev.treyer.sagapay.ledger.domain;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** The accounts and amount of a call on a transfer, by which a replay of its id is recognised. */
public record TransferRequest(UUID fromAccountId, UUID toAccountId, BigDecimal amount) {

    public boolean isSameRequest(TransferRequest recorded) {
        return Objects.equals(fromAccountId, recorded.fromAccountId)
                && Objects.equals(toAccountId, recorded.toAccountId)
                && amount.compareTo(recorded.amount) == 0;
    }
}
