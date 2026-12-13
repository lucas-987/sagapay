package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;

import java.time.Instant;
import java.util.List;

/** The transfers left waiting, which the scheduled jobs pick up. */
public interface TransferBacklogPort {

    /** At most {@code limit}, the longest in {@code status} first, then by id. */
    List<Transfer> listStuck(TransferStatus status, Instant cutoff, int limit);

    /** FAILED transfers whose reservation is still to release, FAILED since before
     * {@code cutoff}: at most {@code limit}, in the same order. */
    List<Transfer> listReleasesPending(Instant cutoff, int limit);

    /** At most {@code limit} transfers in screening whose screening deadline is before {@code now},
     * the oldest deadline first, then by id. */
    List<Transfer> listOverdueScreenings(Instant now, int limit);

    /** At most {@code limit} blocked transfers whose confirmation deadline is before {@code now}, the
     * oldest deadline first, then by id. */
    List<Transfer> listOverdueConfirmations(Instant now, int limit);
}
