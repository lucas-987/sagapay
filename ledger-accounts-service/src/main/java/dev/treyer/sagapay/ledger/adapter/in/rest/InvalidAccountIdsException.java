package dev.treyer.sagapay.ledger.adapter.in.rest;

public class InvalidAccountIdsException extends RuntimeException {
    public InvalidAccountIdsException(String message) {
        super(message);
    }

    public InvalidAccountIdsException(String message, Throwable cause) {
        super(message, cause);
    }
}
