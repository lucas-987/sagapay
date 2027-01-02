package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferTransitionPort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepName;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepOutcome;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
class TransferPostgresAdapter
        implements TransferInitiationPort, TransferLookupPort, TransferBacklogPort, TransferTransitionPort {

    private final TransferJpaRepository repository;

    TransferPostgresAdapter(TransferJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public boolean tryInitiate(
            UUID id,
            UUID idempotencyKey,
            UUID senderId,
            UUID senderAccountId,
            UUID recipientId,
            UUID recipientAccountId,
            BigDecimal amount,
            String currency,
            String note) {
        return isApplied(repository.insertIfAbsent(
                id,
                idempotencyKey,
                senderId,
                senderAccountId,
                recipientId,
                recipientAccountId,
                amount,
                currency,
                note));
    }

    @Override
    public Optional<Transfer> find(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<Transfer> lookupByIdempotencyKey(UUID senderId, UUID idempotencyKey) {
        return repository.findBySenderIdAndIdempotencyKey(senderId, idempotencyKey);
    }

    @Override
    public List<Transfer> markStuckInitiatedTransfersForResumption(Instant cutoff, long claimDurationMs, int limit) {
        return repository.claimStuckInitiated(cutoff, claimDurationMs, limit);
    }

    @Override
    public List<Transfer> markStuckClearedTransfersForResumption(Instant cutoff, long claimDurationMs, int limit) {
        return repository.claimStuckCleared(cutoff, claimDurationMs, limit);
    }

    @Override
    public List<Transfer> markFailedTransfersWithPendingReleaseForResumption(
            Instant cutoff, long claimDurationMs, int limit) {
        return repository.claimFailedWithPendingRelease(cutoff, claimDurationMs, limit);
    }

    @Override
    public void markResumptionsEnded(Collection<UUID> transferIds) {
        repository.endResumptionClaims(transferIds);
    }

    @Override
    public List<Transfer> listTransfersWithOverdueScreening(Instant now, int limit) {
        return repository.findOverdue(
                TransferStatus.SCREENING.name(),
                now,
                limit,
                TransferSagaStepName.SCREEN.name(),
                TransferSagaStepOutcome.RETRY.name());
    }

    @Override
    public List<Transfer> listTransfersWithOverdueConfirmation(Instant now, int limit) {
        return repository.findOverdue(
                TransferStatus.BLOCKED.name(),
                now,
                limit,
                TransferSagaStepName.CONFIRM.name(),
                TransferSagaStepOutcome.RETRY.name());
    }

    @Override
    public List<Transfer> listPageForUser(
            UUID userId,
            boolean includeSent,
            boolean includeReceived,
            TransferStatus status,
            Instant afterCreatedAt,
            UUID afterId,
            int maxRows) {
        return repository.findPageForUser(
                userId, includeSent, includeReceived, status, afterCreatedAt, afterId, PageRequest.ofSize(maxRows));
    }

    @Override
    public Map<TransferStatus, Long> computeUnsettledTransferCountByStatus() {
        return repository.computeUnsettledCountByStatus().stream()
                .collect(Collectors.toMap(
                        TransferJpaRepository.StatusCount::getStatus, TransferJpaRepository.StatusCount::getTotal));
    }

    @Override
    public boolean tryAdvanceInitiatedToScreening(UUID id, UUID reservationId, Instant reservationExpiresAt) {
        return isApplied(repository.transitionWithReservation(
                id, TransferStatus.INITIATED, TransferStatus.SCREENING, reservationId, reservationExpiresAt));
    }

    @Override
    public boolean tryAdvanceClearedToPosted(UUID id) {
        return isApplied(repository.transitionStatus(id, TransferStatus.CLEARED, TransferStatus.POSTED));
    }

    @Override
    public boolean tryAdvanceScreeningToCleared(
            UUID id, BigDecimal screeningScore, List<String> screeningReasons, Instant now) {
        return isApplied(repository.transitionToCleared(id, screeningScore, screeningReasons, now));
    }

    @Override
    public boolean tryAdvanceScreeningToBlocked(
            UUID id, BigDecimal screeningScore, List<String> screeningReasons, Instant now) {
        return isApplied(repository.transitionToBlocked(id, screeningScore, screeningReasons, now));
    }

    @Override
    public boolean tryExpireFlagged(UUID id, BigDecimal screeningScore, List<String> screeningReasons, Instant now) {
        return isApplied(repository.transitionFlaggedToExpired(id, screeningScore, screeningReasons, now));
    }

    @Override
    public boolean tryConfirm(UUID id, Instant now) {
        return isApplied(repository.transitionBlockedToCleared(
                id, now, TransferSagaStepName.CONFIRM.name(), TransferSagaStepOutcome.RETRY.name()));
    }

    @Override
    public boolean tryAdvanceInitiatedToFailed(UUID id, TransferFailureReason failureReason) {
        return tryAdvanceToFailed(id, TransferStatus.INITIATED, failureReason);
    }

    @Override
    public boolean tryAdvanceScreeningToFailed(UUID id, TransferFailureReason failureReason) {
        return tryAdvanceToFailed(id, TransferStatus.SCREENING, failureReason);
    }

    @Override
    public boolean tryAdvanceBlockedToFailed(UUID id, TransferFailureReason failureReason) {
        return tryAdvanceToFailed(id, TransferStatus.BLOCKED, failureReason);
    }

    @Override
    public boolean tryAdvanceClearedToFailed(UUID id, TransferFailureReason failureReason) {
        return tryAdvanceToFailed(id, TransferStatus.CLEARED, failureReason);
    }

    @Override
    public void markReservationReleasePending(UUID id) {
        repository.setReleasePending(id, true);
    }

    @Override
    public void markReservationReleaseSettled(UUID id) {
        repository.setReleasePending(id, false);
    }

    private boolean tryAdvanceToFailed(UUID id, TransferStatus fromStatus, TransferFailureReason failureReason) {
        return isApplied(repository.transitionToFailed(id, fromStatus, TransferStatus.FAILED, failureReason));
    }

    // A transition names its transfer by id, so it changes that row or none.
    private static boolean isApplied(int changedRows) {
        return changedRows == 1;
    }
}
