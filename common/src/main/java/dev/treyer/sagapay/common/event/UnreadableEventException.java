package dev.treyer.sagapay.common.event;

/** The bytes are not an event the reader can decode, and reading them again changes nothing. */
public class UnreadableEventException extends RuntimeException {

    public UnreadableEventException(String message) {
        super(message);
    }

    public UnreadableEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
