package dev.treyer.sagapay.ledger.domain;

import java.math.BigDecimal;

public class AmountNotPositiveException extends RuntimeException {
    public AmountNotPositiveException(BigDecimal amount) {
        super("amount must be positive: " + amount);
    }
}
