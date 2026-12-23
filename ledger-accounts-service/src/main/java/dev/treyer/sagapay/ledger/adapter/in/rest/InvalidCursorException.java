package dev.treyer.sagapay.ledger.adapter.in.rest;

public class InvalidCursorException extends RuntimeException {
    public InvalidCursorException(String message, Throwable cause) {
        super(message, cause);
    }
}
