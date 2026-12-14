package dev.treyer.sagapay.orchestrator.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * What becomes of a flagged transfer: it waits for the sender's confirmation until a deadline, or it
 * fails at once because its reservation would expire before the sender could answer.
 */
public sealed interface FlaggedTransferDecision {

    /**
     * The confirmation window ends at {@code verdictAt + window}, but never after the reservation's
     * expiry less {@code margin}: the funds must still be held when the sender confirms. A verdict that
     * comes at or after that limit leaves no time at all.
     */
    static FlaggedTransferDecision fromScreeningResult(
            ScreeningResult result, Instant verdictAt, Instant reservationExpiresAt, Duration window, Duration margin) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(verdictAt, "verdictAt");
        Objects.requireNonNull(reservationExpiresAt, "reservationExpiresAt");
        Objects.requireNonNull(window, "window");
        Objects.requireNonNull(margin, "margin");
        // The deadline is stored at microsecond precision: it is cut the same way here so that the
        // event carries the value the step reads back.
        Instant windowEnd = verdictAt.plus(window).truncatedTo(ChronoUnit.MICROS);
        Instant latestDeadline = reservationExpiresAt.minus(margin).truncatedTo(ChronoUnit.MICROS);
        Instant deadline = windowEnd.isBefore(latestDeadline) ? windowEnd : latestDeadline;
        if (!deadline.isAfter(verdictAt)) {
            return new FailAtOnce(new TransferSagaStep.Screen.FlaggedTooLate(
                    result.transferId(), verdictAt, result.score(), result.reasons()));
        }
        return new AwaitConfirmation(
                new TransferSagaStep.Confirm.Opened(
                        result.transferId(), verdictAt, deadline, result.score(), result.reasons()),
                !deadline.equals(windowEnd));
    }

    /** {@code isShortened}: the reservation's expiry capped the window. */
    record AwaitConfirmation(TransferSagaStep.Confirm.Opened step, boolean isShortened)
            implements FlaggedTransferDecision {}

    record FailAtOnce(TransferSagaStep.Screen.FlaggedTooLate step) implements FlaggedTransferDecision {}
}
