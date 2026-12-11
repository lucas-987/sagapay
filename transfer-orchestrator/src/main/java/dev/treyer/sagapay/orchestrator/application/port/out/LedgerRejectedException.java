package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.SagaStep;

import java.util.Objects;

/** A definitive refusal: retrying cannot succeed, so the saga fails the transfer.
 * Ignored by the circuit breaker, since it proves the ledger is up. */
public class LedgerRejectedException extends RuntimeException {

    private final SagaStep.Rejection rejection;

    public LedgerRejectedException(SagaStep.Rejection rejection, Throwable cause) {
        super(Objects.requireNonNull(rejection, "rejection").message(), cause);
        this.rejection = rejection;
    }

    /** What the ledger answered, as the saga step that records the refusal keeps it. */
    public SagaStep.Rejection rejection() {
        return rejection;
    }
}
