package dev.treyer.sagapay.orchestrator.application.port.out;

import java.util.UUID;

public interface ScreeningResultIdempotencyPort {

    /** @return false when this consumer already recorded the event. */
    boolean tryMarkProcessed(UUID eventId, String consumer);
}
