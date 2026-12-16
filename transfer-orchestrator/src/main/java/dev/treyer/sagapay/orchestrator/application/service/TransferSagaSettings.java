package dev.treyer.sagapay.orchestrator.application.service;

/** The timings of the saga and the size of its batches. */
public record TransferSagaSettings(
        long resumptionGracePeriodMs,
        long screeningTimeoutMs,
        long confirmationWindowMs,
        long reservationMarginMs,
        int overdueBatchSize,
        int resumptionBatchSize) {}
