package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.OutboxPort;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.ProcessedEventPort;
import dev.treyer.sagapay.orchestrator.application.port.out.SagaStepPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferPort;
import dev.treyer.sagapay.orchestrator.domain.FailureReason;
import dev.treyer.sagapay.orchestrator.domain.FlaggedTransferDecision;
import dev.treyer.sagapay.orchestrator.domain.FraudResult;
import dev.treyer.sagapay.orchestrator.domain.SagaStep;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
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
class SagaTransitionWriter {

    /** {@code BLOCKED_SHORTENED}: the reservation expires before the end of the usual window.
     * {@code EXPIRED}: it leaves no time at all, so the transfer failed with a release pending. */
    enum FlagOutcome {
        SKIPPED,
        BLOCKED,
        BLOCKED_SHORTENED,
        EXPIRED
    }

    private static final String FRAUD_CONSUMER = "orchestrator-fraud";

    private final TransferPort transfers;
    private final SagaStepPort sagaSteps;
    private final OutboxPort outbox;
    private final ProcessedEventPort processedEvents;
    private final Clock clock;
    private final Duration screeningTimeout;
    private final Duration confirmationWindow;
    private final Duration reservationMargin;

    SagaTransitionWriter(
            TransferPort transfers,
            SagaStepPort sagaSteps,
            OutboxPort outbox,
            ProcessedEventPort processedEvents,
            Clock clock,
            SagaSettings settings) {
        this.transfers = transfers;
        this.sagaSteps = sagaSteps;
        this.outbox = outbox;
        this.processedEvents = processedEvents;
        this.clock = clock;
        this.screeningTimeout = Duration.ofMillis(settings.screeningTimeoutMs());
        this.confirmationWindow = Duration.ofMillis(settings.confirmationWindowMs());
        this.reservationMargin = Duration.ofMillis(settings.reservationMarginMs());
    }

    /** @return false when a concurrent caller already moved the transfer on. */
    @Transactional
    boolean tryApplyReserved(UUID transferId, Transfer transfer, UUID reservationId, Instant reservationExpiresAt) {
        int updated = transfers.transitionWithReservation(
                transferId, TransferStatus.INITIATED, TransferStatus.SCREENING, reservationId, reservationExpiresAt);
        if (updated == 0) {
            return false;
        }
        Instant now = clock.instant();
        sagaSteps.save(new SagaStep.Reserve.Reserved(transferId, now));
        outbox.save(new OutgoingTransferEvent.FundsReserved(transfer, now));
        sagaSteps.save(SagaStep.Screen.Opened.withTimeout(transferId, now, screeningTimeout));
        return true;
    }

    /** The event is recorded even when the transfer is not being screened or its screening
     * deadline has passed: a late result changes nothing, and the deadline sweep ends the transfer.
     * @return true when this call moved the transfer to {@code CLEARED}. */
    @Transactional
    boolean tryApplyCleared(FraudResult result) {
        if (!processedEvents.tryMarkProcessed(result.eventId(), FRAUD_CONSUMER)) {
            return false;
        }
        Instant now = clock.instant();
        int updated = transfers.transitionToCleared(result.transferId(), result.score(), result.reasons(), now);
        if (updated == 0) {
            return false;
        }
        sagaSteps.save(new SagaStep.Screen.Cleared(result.transferId(), now, result.score(), result.reasons()));
        return true;
    }

    /** Same rule as {@link #tryApplyCleared}. A transfer moved to {@code BLOCKED} also gets its
     * {@code TransferBlocked} event, which carries the confirmation deadline and neither the score
     * nor the reasons. The reservation stays held, so the ledger is not called, unless it would
     * expire before the sender can answer: see {@link FlagOutcome#EXPIRED}. */
    @Transactional
    FlagOutcome tryApplyFlagged(FraudResult result) {
        if (!processedEvents.tryMarkProcessed(result.eventId(), FRAUD_CONSUMER)) {
            return FlagOutcome.SKIPPED;
        }
        Transfer transfer = transfers.findById(result.transferId()).orElse(null);
        if (transfer == null || transfer.getStatus() != TransferStatus.SCREENING) {
            return FlagOutcome.SKIPPED;
        }
        Instant now = clock.instant();
        return switch (FlaggedTransferDecision.decide(
                result, now, transfer.getReservationExpiresAt(), confirmationWindow, reservationMargin)) {
            case FlaggedTransferDecision.AwaitConfirmation await -> tryBlock(transfer, result, await);
            case FlaggedTransferDecision.FailAtOnce fail -> tryExpireFlagged(transfer, result, fail.step());
        };
    }

    private FlagOutcome tryBlock(
            Transfer transfer, FraudResult result, FlaggedTransferDecision.AwaitConfirmation decision) {
        SagaStep.Confirm.Opened confirmation = decision.step();
        int updated =
                transfers.transitionToBlocked(result.transferId(), result.score(), result.reasons(), confirmation.at());
        if (updated == 0) {
            return FlagOutcome.SKIPPED;
        }
        sagaSteps.save(confirmation);
        outbox.save(new OutgoingTransferEvent.TransferBlocked(transfer, confirmation.at(), confirmation.deadline()));
        return decision.isShortened() ? FlagOutcome.BLOCKED_SHORTENED : FlagOutcome.BLOCKED;
    }

    private FlagOutcome tryExpireFlagged(Transfer transfer, FraudResult result, SagaStep.Screen.FlaggedTooLate step) {
        UUID transferId = transfer.getId();
        Instant now = step.at();
        int updated = transfers.transitionFlaggedToExpired(transferId, result.score(), result.reasons(), now);
        if (updated == 0) {
            return FlagOutcome.SKIPPED;
        }
        sagaSteps.save(step);
        outbox.save(new OutgoingTransferEvent.TransferFailed(transfer, now, FailureReason.VERIFICATION_EXPIRED));
        recordReleasePending(transferId);
        return FlagOutcome.EXPIRED;
    }

    /** The sender's verification closes the open CONFIRM step, so the transfer is cleared on its
     * existing reservation and the ledger is not called here.
     * @return true when this call moved the transfer to {@code CLEARED}. */
    @Transactional
    boolean tryApplyConfirmed(UUID transferId, Instant now) {
        int updated = transfers.transitionBlockedToCleared(transferId, now);
        if (updated == 0) {
            return false;
        }
        sagaSteps.save(new SagaStep.Confirm.Confirmed(transferId, clock.instant()));
        return true;
    }

    @Transactional
    boolean tryApplyPosted(UUID transferId, Transfer transfer) {
        int updated = transfers.transitionStatus(transferId, TransferStatus.CLEARED, TransferStatus.POSTED);
        if (updated == 0) {
            return false;
        }
        sagaSteps.save(new SagaStep.Post.Posted(transferId, clock.instant()));
        outbox.save(new OutgoingTransferEvent.TransferPosted(transfer, clock.instant()));
        return true;
    }

    @Transactional
    boolean tryApplyInsufficientFunds(UUID transferId, Transfer transfer) {
        FailureReason failureReason = FailureReason.INSUFFICIENT_FUNDS;
        int updated = transfers.transitionToFailed(
                transferId, TransferStatus.INITIATED, TransferStatus.FAILED, failureReason);
        if (updated == 0) {
            return false;
        }
        sagaSteps.save(new SagaStep.Reserve.Rejected(transferId, clock.instant(), null));
        outbox.save(new OutgoingTransferEvent.TransferFailed(transfer, clock.instant(), failureReason));
        return true;
    }

    /** The ledger's answer is kept with the step. */
    @Transactional
    boolean tryApplyReservationRejected(
            UUID transferId,
            Transfer transfer,
            TransferStatus fromStatus,
            FailureReason failureReason,
            SagaStep.Rejection rejection) {
        if (!tryFail(transferId, transfer, fromStatus, failureReason)) {
            return false;
        }
        sagaSteps.save(new SagaStep.Reserve.Rejected(transferId, clock.instant(), rejection));
        return true;
    }

    /** Same as {@link #tryApplyReservationRejected} for the posting, plus the pending release of the
     * reservation the transfer holds, so a crash after this transaction cannot lose it. */
    @Transactional
    boolean tryApplyPostingRejected(
            UUID transferId,
            Transfer transfer,
            TransferStatus fromStatus,
            FailureReason failureReason,
            SagaStep.Rejection rejection) {
        if (!tryFail(transferId, transfer, fromStatus, failureReason)) {
            return false;
        }
        sagaSteps.save(new SagaStep.Post.Rejected(transferId, clock.instant(), rejection));
        recordReleasePending(transferId);
        return true;
    }

    /** The transfer holds a reservation whatever the waiting status it leaves.
     * @return false when a concurrent caller already moved the transfer on. */
    @Transactional
    boolean tryApplyTimedOut(
            UUID transferId, Transfer transfer, TransferStatus fromStatus, FailureReason failureReason) {
        if (!tryFail(transferId, transfer, fromStatus, failureReason)) {
            return false;
        }
        recordReleasePending(transferId);
        return true;
    }

    @Transactional
    void recordReleased(UUID transferId) {
        sagaSteps.save(new SagaStep.Release.Released(transferId, clock.instant()));
        transfers.setReleasePending(transferId, false);
    }

    @Transactional
    void recordReleaseRefused(UUID transferId, SagaStep.Rejection rejection) {
        sagaSteps.save(new SagaStep.Release.Rejected(transferId, clock.instant(), rejection));
        transfers.setReleasePending(transferId, false);
    }

    private void recordReleasePending(UUID transferId) {
        sagaSteps.save(new SagaStep.Release.Pending(transferId, clock.instant()));
        transfers.setReleasePending(transferId, true);
    }

    /** The compare-and-set to {@code FAILED} and its {@code TransferFailed} event.
     * @return false when a concurrent caller already moved the transfer on. */
    private boolean tryFail(
            UUID transferId, Transfer transfer, TransferStatus fromStatus, FailureReason failureReason) {
        int updated = transfers.transitionToFailed(transferId, fromStatus, TransferStatus.FAILED, failureReason);
        if (updated == 0) {
            return false;
        }
        outbox.save(new OutgoingTransferEvent.TransferFailed(transfer, clock.instant(), failureReason));
        return true;
    }
}
