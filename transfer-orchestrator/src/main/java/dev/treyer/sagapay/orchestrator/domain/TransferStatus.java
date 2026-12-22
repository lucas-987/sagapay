package dev.treyer.sagapay.orchestrator.domain;

/**
 * SCREENING: funds reserved, waiting for the fraud verdict. BLOCKED: flagged, waiting for
 * the sender's confirmation. CLEARED: fraud cleared or sender confirmed, ready to post.
 * A transfer is settled once it is POSTED or FAILED.
 */
public enum TransferStatus {
    INITIATED,
    POSTED,
    FAILED,
    SCREENING,
    CLEARED,
    BLOCKED;

    public boolean isSettled() {
        return this == POSTED || this == FAILED;
    }
}
