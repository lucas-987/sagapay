package dev.treyer.sagapay.common.event;

/** The registry did not answer the question: asking again can succeed. */
public class SchemaRegistryUnavailableException extends RuntimeException {

    public SchemaRegistryUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
