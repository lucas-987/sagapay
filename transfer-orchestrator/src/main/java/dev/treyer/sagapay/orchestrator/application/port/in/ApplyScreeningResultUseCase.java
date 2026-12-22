package dev.treyer.sagapay.orchestrator.application.port.in;

import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;

public interface ApplyScreeningResultUseCase {

    /** Safe to call again with the same result: it is applied once. */
    void applyScreeningResult(ScreeningResult result);
}
