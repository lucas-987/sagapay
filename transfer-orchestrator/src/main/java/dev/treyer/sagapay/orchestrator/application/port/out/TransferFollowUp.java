package dev.treyer.sagapay.orchestrator.application.port.out;

/** What the service does to a transfer after the request that made it, outside any request. */
public enum TransferFollowUp {
    /** A stuck transfer moved on to its next step. */
    RESUMPTION,
    /** An overdue transfer failed, and its reservation released. */
    EXPIRY
}
