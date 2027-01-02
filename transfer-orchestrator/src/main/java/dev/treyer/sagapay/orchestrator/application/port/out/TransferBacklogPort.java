package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The transfers left waiting, which the scheduled jobs pick up. */
public interface TransferBacklogPort {

    /**
     * Claims for the caller at most {@code limit} transfers INITIATED since before {@code cutoff},
     * the longest so first, then by id: for {@code claimDurationMs}, no other call returns them. A
     * transfer already claimed is passed over, not waited for.
     */
    List<Transfer> markStuckInitiatedTransfersForResumption(Instant cutoff, long claimDurationMs, int limit);

    /** Claims the transfers CLEARED since before {@code cutoff}, in the same way. */
    List<Transfer> markStuckClearedTransfersForResumption(Instant cutoff, long claimDurationMs, int limit);

    /** Claims the FAILED transfers whose reservation is still to release, FAILED since before
     * {@code cutoff}, in the same way. */
    List<Transfer> markFailedTransfersWithPendingReleaseForResumption(Instant cutoff, long claimDurationMs, int limit);

    /** Ends the claims, so that the next call may return these transfers again. */
    void markResumptionsEnded(Collection<UUID> transferIds);

    /** At most {@code limit} transfers in screening whose screening deadline is before {@code now},
     * the oldest deadline first, then by id. */
    List<Transfer> listTransfersWithOverdueScreening(Instant now, int limit);

    /** At most {@code limit} blocked transfers whose confirmation deadline is before {@code now}, the
     * oldest deadline first, then by id. */
    List<Transfer> listTransfersWithOverdueConfirmation(Instant now, int limit);

    /** How many transfers are in each state they leave by settling; a state with none is absent. */
    Map<TransferStatus, Long> computeUnsettledTransferCountByStatus();
}
