package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The transition methods return false when the transfer is not in the status they leave. */
public interface TransferTransitionPort {

    boolean tryAdvanceInitiatedToScreening(UUID id, UUID reservationId, Instant reservationExpiresAt);

    boolean tryAdvanceClearedToPosted(UUID id);

    /** The three screening outcomes return false as well once the screening deadline is past at
     * {@code now}. */
    boolean tryAdvanceScreeningToCleared(
            UUID id, BigDecimal screeningScore, List<String> screeningReasons, Instant now);

    boolean tryAdvanceScreeningToBlocked(
            UUID id, BigDecimal screeningScore, List<String> screeningReasons, Instant now);

    /** A flagged transfer whose reservation leaves the sender no time to confirm. */
    boolean tryExpireFlagged(UUID id, BigDecimal screeningScore, List<String> screeningReasons, Instant now);

    /** Only while the confirmation deadline is not past at {@code now}. */
    boolean tryConfirm(UUID id, Instant now);

    boolean tryAdvanceInitiatedToFailed(UUID id, TransferFailureReason failureReason);

    boolean tryAdvanceScreeningToFailed(UUID id, TransferFailureReason failureReason);

    boolean tryAdvanceBlockedToFailed(UUID id, TransferFailureReason failureReason);

    boolean tryAdvanceClearedToFailed(UUID id, TransferFailureReason failureReason);

    void markReservationReleasePending(UUID id);

    /** Nothing is left to release: the ledger released the reservation, or refused to. */
    void markReservationReleaseSettled(UUID id);
}
