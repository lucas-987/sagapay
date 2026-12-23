package dev.treyer.sagapay.ledger.application.port.in;

/** Its own error code: an unknown handle is not an unknown account id. */
public class HandleUnknownException extends RuntimeException {
    public HandleUnknownException(String handle) {
        super("unknown handle " + handle);
    }
}
