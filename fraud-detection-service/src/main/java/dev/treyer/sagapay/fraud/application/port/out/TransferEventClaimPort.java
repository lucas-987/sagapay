package dev.treyer.sagapay.fraud.application.port.out;

import java.util.UUID;

public interface TransferEventClaimPort {

    /** @return false when this consumer had already recorded the event. */
    boolean tryRecord(UUID eventId, String consumer);
}
