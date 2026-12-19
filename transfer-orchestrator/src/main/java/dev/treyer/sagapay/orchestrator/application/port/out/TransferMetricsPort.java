package dev.treyer.sagapay.orchestrator.application.port.out;

public interface TransferMetricsPort {

    /** A reservation expiring too soon cut the window a blocked transfer gets: the sign that the
     * ledger's reservation time does not fit the saga's timings. */
    void markConfirmationWindowShortened();

    /** The money moved: the transfer reached its final state {@code POSTED}. */
    void markTransferPosted();

    /** The transfer reached its final state {@code FAILED}: the money did not move. */
    void markTransferFailed();
}
