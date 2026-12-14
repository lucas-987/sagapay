package dev.treyer.sagapay.orchestrator.application.port.in;

public class TransferPageSizeOutOfBoundsException extends RuntimeException {
    public TransferPageSizeOutOfBoundsException(int limit, int max) {
        super("limit must be between 1 and " + max + ", was " + limit);
    }
}
