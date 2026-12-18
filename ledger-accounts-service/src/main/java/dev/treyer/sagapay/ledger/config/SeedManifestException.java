package dev.treyer.sagapay.ledger.config;

/** A manifest that cannot be read or is not valid: the local seed stops the startup with it. */
public class SeedManifestException extends RuntimeException {

    public SeedManifestException(String message) {
        super(message);
    }

    public SeedManifestException(String message, Throwable cause) {
        super(message, cause);
    }
}
