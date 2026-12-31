package dev.treyer.sagapay.fraud.application.port.out;

import java.time.Instant;

/**
 * Bounds what is kept of the fraud results recorded for publication. Deleting one loses no
 * publication: what is published is its recording, as the database logged it.
 */
public interface FraudResultOutboxPort {

    /**
     * Deletes the results stored before the instant, oldest first and no more than the limit,
     * without waiting for those another instance is deleting.
     *
     * @return how many were deleted
     */
    int purgeFraudResults(Instant storedBefore, int limit);
}
