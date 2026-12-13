package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.FailureReason;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferPort {

    /** @return false when a transfer with this sender and idempotency key already exists. */
    boolean tryInitiate(
            UUID id,
            UUID idempotencyKey,
            UUID senderId,
            UUID senderAccountId,
            UUID recipientId,
            UUID recipientAccountId,
            BigDecimal amount,
            String currency,
            String note);

    Optional<Transfer> find(UUID id);

    Optional<Transfer> lookupByIdempotencyKey(UUID senderId, UUID idempotencyKey);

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

    /** Newest first, strictly after {@code (afterCreatedAt, afterId)} when given. */
    List<Transfer> listPageForUser(
            UUID userId,
            boolean includeSent,
            boolean includeReceived,
            TransferStatus status,
            Instant afterCreatedAt,
            UUID afterId,
            int maxRows);

    /** The transition methods return false when the transfer is not in the status they leave. */
    boolean tryAdvanceToScreening(
            UUID id,
            TransferStatus fromStatus,
            TransferStatus toStatus,
            UUID reservationId,
            Instant reservationExpiresAt);

    boolean tryAdvanceToPosted(UUID id, TransferStatus fromStatus, TransferStatus toStatus);

    /** The three screening outcomes return false as well once the screening deadline is past at {@code now}. */
    boolean tryApplyCleared(UUID id, BigDecimal fraudScore, List<String> fraudReasons, Instant now);

    boolean tryApplyFlagged(UUID id, BigDecimal fraudScore, List<String> fraudReasons, Instant now);

    /** A flagged transfer whose reservation leaves the sender no time to confirm. */
    boolean tryExpireFlagged(UUID id, BigDecimal fraudScore, List<String> fraudReasons, Instant now);

    /** Only while the confirmation deadline is not past at {@code now}. */
    boolean tryConfirm(UUID id, Instant now);

    boolean tryAdvanceToFailed(UUID id, TransferStatus fromStatus, FailureReason failureReason);

    void markReleasePending(UUID id);

    /** Nothing is left to release: the ledger released the reservation, or refused to. */
    void markReleaseSettled(UUID id);
}
