package dev.treyer.sagapay.orchestrator.application.port.out;

import java.time.Instant;

/**
 * Bounds what is kept of the transfer events recorded for publication. Deleting one loses no
 * publication: what is published is its recording, as the database logged it.
 */
public interface TransferEventOutboxPort {

    /**
     * Deletes the events stored before the instant, oldest first and no more than the limit,
     * without waiting for those another instance is deleting.
     *
     * @return how many were deleted
     */
    int purgeTransferEvents(Instant storedBefore, int limit);
}
