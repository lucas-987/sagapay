package dev.treyer.sagapay.ledger.application.port.in;

import dev.treyer.sagapay.ledger.domain.Account;

/**
 * Registers an account unless its handle is already registered under the same id, so that
 * registering it again changes nothing, its balance included. Offered to the local seed only: no
 * endpoint creates an account.
 */
public interface RegisterAccountUseCase {
    /** @throws AccountHandleTakenException when the handle belongs to an account of another id */
    AccountRegistration registerAccount(Account account);
}
