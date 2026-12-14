package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.ScreeningResultClaimPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferTransitionPort;
import dev.treyer.sagapay.orchestrator.domain.FlaggedTransferDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Each transition is a short transaction run after the ledger call returned, so no
 * transaction spans a network round trip. A separate bean: {@code @Transactional}
 * is ignored on calls within the same class.
 */
@Component
class TransferSagaTransitionWriter {

    /** {@code BLOCKED_SHORTENED}: the reservation expires before the end of the usual window.
     * {@code EXPIRED}: it leaves no time at all, so the transfer failed with a release pending. */
    enum FlagOutcome {
        SKIPPED,
        BLOCKED,
        BLOCKED_SHORTENED,
        EXPIRED
    }

    private static final String FRAUD_CONSUMER = "orchestrator-fraud";

    private final TransferLookupPort transferLookup;
    private final TransferTransitionPort transferTransitions;
    private final TransferSagaStepStorePort transferSagaStepStore;
    private final TransferEventPublishingPort transferEventPublishing;
    private final ScreeningResultClaimPort screeningResultClaim;
    private final Clock clock;
    private final Duration screeningTimeout;
    private final Duration confirmationWindow;
    private final Duration reservationMargin;

    TransferSagaTransitionWriter(
            TransferLookupPort transferLookup,
            TransferTransitionPort transferTransitions,
            TransferSagaStepStorePort transferSagaStepStore,
            TransferEventPublishingPort transferEventPublishing,
            ScreeningResultClaimPort screeningResultClaim,
            Clock clock,
            TransferSagaSettings settings) {
        this.transferLookup = transferLookup;
        this.transferTransitions = transferTransitions;
        this.transferSagaStepStore = transferSagaStepStore;
        this.transferEventPublishing = transferEventPublishing;
        this.screeningResultClaim = screeningResultClaim;
        this.clock = clock;
        this.screeningTimeout = Duration.ofMillis(settings.screeningTimeoutMs());
        this.confirmationWindow = Duration.ofMillis(settings.confirmationWindowMs());
        this.reservationMargin = Duration.ofMillis(settings.reservationMarginMs());
    }

    /** @return false when a concurrent caller already moved the transfer on. */
    @Transactional
    boolean tryApplyReserved(UUID transferId, Transfer transfer, UUID reservationId, Instant reservationExpiresAt) {
        if (!transferTransitions.tryAdvanceInitiatedToScreening(transferId, reservationId, reservationExpiresAt)) {
            return false;
        }
        Instant now = clock.instant();
        transferSagaStepStore.save(new TransferSagaStep.Reserve.Reserved(transferId, now));
        transferEventPublishing.enqueue(new OutgoingTransferEvent.FundsReserved(transfer, now));
        transferSagaStepStore.save(TransferSagaStep.Screen.Opened.newInstance(transferId, now, screeningTimeout));
        return true;
    }

    /** The event is recorded even when the transfer is not being screened or its screening
     * deadline has passed: a late result changes nothing, and the expiry job ends the transfer.
     * @return true when this call moved the transfer to {@code CLEARED}. */
    @Transactional
    boolean tryApplyCleared(ScreeningResult result) {
        if (!screeningResultClaim.tryMarkProcessed(result.eventId(), FRAUD_CONSUMER)) {
            return false;
        }
        Instant now = clock.instant();
        if (!transferTransitions.tryApplyCleared(result.transferId(), result.score(), result.reasons(), now)) {
            return false;
        }
        transferSagaStepStore.save(
                new TransferSagaStep.Screen.Cleared(result.transferId(), now, result.score(), result.reasons()));
        return true;
    }

    /** Same rule as {@link #tryApplyCleared}. A transfer moved to {@code BLOCKED} also gets its
     * {@code TransferBlocked} event, which carries the confirmation deadline and neither the score
     * nor the reasons. The reservation stays held, so the ledger is not called, unless it would
     * expire before the sender can answer: see {@link FlagOutcome#EXPIRED}. */
    @Transactional
    FlagOutcome applyFlagged(ScreeningResult result) {
        if (!screeningResultClaim.tryMarkProcessed(result.eventId(), FRAUD_CONSUMER)) {
            return FlagOutcome.SKIPPED;
        }
        Transfer transfer = transferLookup.find(result.transferId()).orElse(null);
        if (transfer == null || transfer.getStatus() != TransferStatus.SCREENING) {
            return FlagOutcome.SKIPPED;
        }
        Instant now = clock.instant();
        return switch (FlaggedTransferDecision.fromScreeningResult(
                result, now, transfer.getReservationExpiresAt(), confirmationWindow, reservationMargin)) {
            case FlaggedTransferDecision.AwaitConfirmation await -> advanceToBlocked(transfer, result, await);
            case FlaggedTransferDecision.FailAtOnce fail -> expireFlagged(transfer, result, fail.step());
        };
    }

    private FlagOutcome advanceToBlocked(
            Transfer transfer, ScreeningResult result, FlaggedTransferDecision.AwaitConfirmation decision) {
        TransferSagaStep.Confirm.Opened confirmation = decision.step();
        if (!transferTransitions.tryApplyFlagged(
                result.transferId(), result.score(), result.reasons(), confirmation.at())) {
            return FlagOutcome.SKIPPED;
        }
        transferSagaStepStore.save(confirmation);
        transferEventPublishing.enqueue(
                new OutgoingTransferEvent.TransferBlocked(transfer, confirmation.at(), confirmation.deadline()));
        return decision.isShortened() ? FlagOutcome.BLOCKED_SHORTENED : FlagOutcome.BLOCKED;
    }

    private FlagOutcome expireFlagged(
            Transfer transfer, ScreeningResult result, TransferSagaStep.Screen.FlaggedTooLate step) {
        UUID transferId = transfer.getId();
        Instant now = step.at();
        if (!transferTransitions.tryExpireFlagged(transferId, result.score(), result.reasons(), now)) {
            return FlagOutcome.SKIPPED;
        }
        transferSagaStepStore.save(step);
        transferEventPublishing.enqueue(
                new OutgoingTransferEvent.TransferFailed(transfer, now, TransferFailureReason.VERIFICATION_EXPIRED));
        markReleasePending(transferId);
        return FlagOutcome.EXPIRED;
    }

    /** The sender's verification closes the open CONFIRM step, so the transfer is cleared on its
     * existing reservation and the ledger is not called here.
     * @return true when this call moved the transfer to {@code CLEARED}. */
    @Transactional
    boolean tryApplyConfirmed(UUID transferId, Instant now) {
        if (!transferTransitions.tryConfirm(transferId, now)) {
            return false;
        }
        transferSagaStepStore.save(new TransferSagaStep.Confirm.Confirmed(transferId, clock.instant()));
        return true;
    }

    @Transactional
    boolean tryApplyPosted(UUID transferId, Transfer transfer) {
        if (!transferTransitions.tryAdvanceClearedToPosted(transferId)) {
            return false;
        }
        transferSagaStepStore.save(new TransferSagaStep.Post.Posted(transferId, clock.instant()));
        transferEventPublishing.enqueue(new OutgoingTransferEvent.TransferPosted(transfer, clock.instant()));
        return true;
    }

    @Transactional
    boolean tryApplyInsufficientFunds(UUID transferId, Transfer transfer) {
        TransferFailureReason failureReason = TransferFailureReason.INSUFFICIENT_FUNDS;
        if (!transferTransitions.tryAdvanceToFailed(transferId, TransferStatus.INITIATED, failureReason)) {
            return false;
        }
        transferSagaStepStore.save(new TransferSagaStep.Reserve.Rejected(transferId, clock.instant(), null));
        transferEventPublishing.enqueue(
                new OutgoingTransferEvent.TransferFailed(transfer, clock.instant(), failureReason));
        return true;
    }

    /** The ledger's answer is kept with the step. */
    @Transactional
    boolean tryApplyReservationRejected(
            UUID transferId,
            Transfer transfer,
            TransferStatus fromStatus,
            TransferFailureReason failureReason,
            TransferSagaStep.Rejection rejection) {
        if (!tryAdvanceToFailedAndEnqueueEvent(transferId, transfer, fromStatus, failureReason)) {
            return false;
        }
        transferSagaStepStore.save(new TransferSagaStep.Reserve.Rejected(transferId, clock.instant(), rejection));
        return true;
    }

    /** Same as {@link #tryApplyReservationRejected} for the posting, plus the pending release of the
     * reservation the transfer holds, so a crash after this transaction cannot lose it. */
    @Transactional
    boolean tryApplyPostingRejected(
            UUID transferId,
            Transfer transfer,
            TransferStatus fromStatus,
            TransferFailureReason failureReason,
            TransferSagaStep.Rejection rejection) {
        if (!tryAdvanceToFailedAndEnqueueEvent(transferId, transfer, fromStatus, failureReason)) {
            return false;
        }
        transferSagaStepStore.save(new TransferSagaStep.Post.Rejected(transferId, clock.instant(), rejection));
        markReleasePending(transferId);
        return true;
    }

    /** The transfer holds a reservation whatever the waiting status it leaves.
     * @return false when a concurrent caller already moved the transfer on. */
    @Transactional
    boolean tryApplyTimedOut(
            UUID transferId, Transfer transfer, TransferStatus fromStatus, TransferFailureReason failureReason) {
        if (!tryAdvanceToFailedAndEnqueueEvent(transferId, transfer, fromStatus, failureReason)) {
            return false;
        }
        markReleasePending(transferId);
        return true;
    }

    @Transactional
    void markReleased(UUID transferId) {
        transferSagaStepStore.save(new TransferSagaStep.Release.Released(transferId, clock.instant()));
        transferTransitions.markReleaseSettled(transferId);
    }

    @Transactional
    void markReleaseRefused(UUID transferId, TransferSagaStep.Rejection rejection) {
        transferSagaStepStore.save(new TransferSagaStep.Release.Rejected(transferId, clock.instant(), rejection));
        transferTransitions.markReleaseSettled(transferId);
    }

    private void markReleasePending(UUID transferId) {
        transferSagaStepStore.save(new TransferSagaStep.Release.Pending(transferId, clock.instant()));
        transferTransitions.markReleasePending(transferId);
    }

    /** The compare-and-set to {@code FAILED} and its {@code TransferFailed} event.
     * @return false when a concurrent caller already moved the transfer on. */
    private boolean tryAdvanceToFailedAndEnqueueEvent(
            UUID transferId, Transfer transfer, TransferStatus fromStatus, TransferFailureReason failureReason) {
        if (!transferTransitions.tryAdvanceToFailed(transferId, fromStatus, failureReason)) {
            return false;
        }
        transferEventPublishing.enqueue(
                new OutgoingTransferEvent.TransferFailed(transfer, clock.instant(), failureReason));
        return true;
    }
}
