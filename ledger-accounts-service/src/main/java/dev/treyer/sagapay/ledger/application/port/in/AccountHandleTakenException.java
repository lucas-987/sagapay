package dev.treyer.sagapay.ledger.application.port.in;

import java.util.UUID;

/** The handle of an account to register already belongs to an account of another id. */
public class AccountHandleTakenException extends RuntimeException {

    private final String handle;
    private final UUID registeredId;

    public AccountHandleTakenException(String handle, UUID registeredId) {
        super("the account " + handle + " exists with id " + registeredId);
        this.handle = handle;
        this.registeredId = registeredId;
    }

    public String getHandle() {
        return handle;
    }

    public UUID getRegisteredId() {
        return registeredId;
    }
}
