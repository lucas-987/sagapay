package dev.treyer.sagapay.orchestrator.application.service;

/** The timings of the saga and the size of its batches. */
public record TransferSagaSettings(
        long resumptionGracePeriodMs,
        long screeningTimeoutMs,
        long confirmationWindowMs,
        long reservationMarginMs,
        int overdueBatchSize,
        int resumptionBatchSize,
        int maxParallelResumptionLedgerCalls,
        long resumptionClaimDurationMs,
        long ledgerCallDeadlineMs) {

    public TransferSagaSettings {
        if (resumptionClaimDurationMs / ledgerCallDeadlineMs < 2) {
            throw new IllegalArgumentException(
                    "saga.resumption.claim-duration-ms must be at least twice ledger.grpc.deadline-ms");
        }
    }

    /** The most transfers that can be resumed before their claim expires. */
    public int computeResumptionClaimSize() {
        // One round of ledger calls is kept spare for everything else.
        long ledgerCallRounds = resumptionClaimDurationMs / ledgerCallDeadlineMs - 1;
        return (int) Math.min(resumptionBatchSize, maxParallelResumptionLedgerCalls * ledgerCallRounds);
    }
}
