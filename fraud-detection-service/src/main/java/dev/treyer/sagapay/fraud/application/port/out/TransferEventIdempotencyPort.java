package dev.treyer.sagapay.fraud.application.port.out;

import java.util.UUID;

public interface TransferEventIdempotencyPort {

    /** @return false when this consumer had already processed the event. */
    boolean tryMarkProcessed(UUID eventId, String consumer);
}
