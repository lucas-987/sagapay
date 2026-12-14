package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;

import java.util.List;
import java.util.UUID;

public interface TransferSagaStepStorePort {

    void save(TransferSagaStep step);

    /** Oldest first. */
    List<TransferSagaStep> listStepsOfTransfer(UUID transferId);
}
