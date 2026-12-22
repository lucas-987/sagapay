package dev.treyer.sagapay.ledger.application.port.in;

public class PostingPageSizeOutOfBoundsException extends RuntimeException {
    public PostingPageSizeOutOfBoundsException(int limit, int max) {
        super("limit must be between 1 and " + max + ", was " + limit);
    }
}
