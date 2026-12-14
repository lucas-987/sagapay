package dev.treyer.sagapay.orchestrator.domain;

/** RETRY: the step is still open, waiting for a verdict, a confirmation or a release. */
public enum TransferSagaStepOutcome {
    OK,
    FAILED,
    RETRY,
    COMPENSATED
}
