package dev.treyer.sagapay.ledger.application.port.in;

/** What registering an account did. */
public enum AccountRegistration {
    REGISTERED,
    /** The handle was already registered under the same id: nothing changed. */
    ALREADY_REGISTERED
}
