package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** The transfers left waiting, which the scheduled jobs pick up. */
public interface TransferBacklogPort {

    /** At most {@code limit} transfers INITIATED since before {@code cutoff}, the longest so first,
     * then by id. */
    List<Transfer> listStuckInitiatedTransfers(Instant cutoff, int limit);

    /** At most {@code limit} transfers CLEARED since before {@code cutoff}, in the same order. */
    List<Transfer> listStuckClearedTransfers(Instant cutoff, int limit);

    /** FAILED transfers whose reservation is still to release, FAILED since before
     * {@code cutoff}: at most {@code limit}, in the same order. */
    List<Transfer> listFailedTransfersWithPendingRelease(Instant cutoff, int limit);

    /** At most {@code limit} transfers in screening whose screening deadline is before {@code now},
     * the oldest deadline first, then by id. */
    List<Transfer> listTransfersWithOverdueScreening(Instant now, int limit);

    /** At most {@code limit} blocked transfers whose confirmation deadline is before {@code now}, the
     * oldest deadline first, then by id. */
    List<Transfer> listTransfersWithOverdueConfirmation(Instant now, int limit);

    /** How many transfers are in each state they leave by settling; a state with none is absent. */
    Map<TransferStatus, Long> computeUnsettledTransferCountByStatus();
}
