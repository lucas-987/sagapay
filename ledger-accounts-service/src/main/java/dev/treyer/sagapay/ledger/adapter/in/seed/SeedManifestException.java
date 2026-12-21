package dev.treyer.sagapay.ledger.adapter.in.seed;

/** A manifest that cannot be read or is not valid: the local seed stops the startup with it. */
class SeedManifestException extends RuntimeException {

    SeedManifestException(String message) {
        super(message);
    }

    SeedManifestException(String message, Throwable cause) {
        super(message, cause);
    }
}
