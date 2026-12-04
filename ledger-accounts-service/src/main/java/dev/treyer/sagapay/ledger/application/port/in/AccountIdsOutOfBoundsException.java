package dev.treyer.sagapay.ledger.application.port.in;

public class AccountIdsOutOfBoundsException extends RuntimeException {
    public AccountIdsOutOfBoundsException() {
        super("ids must hold between 1 and " + LookupAccountNamesUseCase.LOOKUP_ACCOUNT_NAMES_MAX_IDS + " account ids");
    }
}
