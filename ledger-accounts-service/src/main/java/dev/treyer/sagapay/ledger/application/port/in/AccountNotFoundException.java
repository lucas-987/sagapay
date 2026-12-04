package dev.treyer.sagapay.ledger.application.port.in;

import java.util.UUID;

public class AccountNotFoundException extends RuntimeException {
    public AccountNotFoundException(UUID accountId) {
        super("unknown account " + accountId);
    }
}
