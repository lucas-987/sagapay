package dev.treyer.sagapay.orchestrator.application.port.in;

public class LimitOutOfBoundsException extends RuntimeException {
    public LimitOutOfBoundsException(int limit, int max) {
        super("limit must be between 1 and " + max + ", was " + limit);
    }
}
