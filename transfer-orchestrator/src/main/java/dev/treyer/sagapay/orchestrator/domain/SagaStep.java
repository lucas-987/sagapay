package dev.treyer.sagapay.orchestrator.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One entry of a transfer's saga history. Each phase of the saga is a type of its own, and the
 * records of a phase are every state it can reach, each with the data it holds.
 */
public sealed interface SagaStep
        permits SagaStep.Reserve, SagaStep.Screen, SagaStep.Confirm, SagaStep.Post, SagaStep.Release {

    UUID transferId();

    Instant at();

    SagaStepName step();

    SagaStepOutcome outcome();

    /** The transfer's own confirmation wait: a transfer holds at most one, whatever steps follow it. */
    static Optional<Confirm.Opened> confirmationOpenedIn(List<SagaStep> steps) {
        return steps.stream()
                .filter(Confirm.Opened.class::isInstance)
                .map(Confirm.Opened.class::cast)
                .findFirst();
    }

    /**
     * An unmodifiable copy that, unlike {@code List.copyOf}, keeps a null element: the fraud
     * result's list is stored as received.
     */
    private static List<String> copyOfReasons(List<String> reasons) {
        return Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(reasons, "reasons")));
    }

    /** A step that stays open until an answer comes or its deadline passes. */
    sealed interface Wait permits Screen.Opened, Confirm.Opened {

        Instant deadline();
    }

    /** A step that holds the fraud service's verdict on the transfer. */
    sealed interface Verdict permits Screen.Cleared, Screen.FlaggedTooLate, Confirm.Opened {

        FraudDecision decision();

        BigDecimal score();

        List<String> reasons();
    }

    /** A step the ledger refused. */
    sealed interface Refusal permits Reserve.Rejected, Post.Rejected, Release.Rejected {

        /** Absent only when the ledger answered without refusing the call: see {@link Reserve.Rejected}. */
        Rejection rejection();
    }

    /** What the ledger answered when it refused a call; the message may be absent from its answer. */
    record Rejection(String ledgerStatus, String message) {

        public Rejection {
            Objects.requireNonNull(ledgerStatus, "ledgerStatus");
        }
    }

    /** The hold of the amount on the sender's account. */
    sealed interface Reserve extends SagaStep permits Reserve.Reserved, Reserve.Rejected {

        @Override
        default SagaStepName step() {
            return SagaStepName.RESERVE;
        }

        record Reserved(UUID transferId, Instant at) implements Reserve {

            public Reserved {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.OK;
            }
        }

        /** {@code rejection} is absent when the ledger answered that the funds are not there. */
        record Rejected(UUID transferId, Instant at, Rejection rejection) implements Reserve, Refusal {

            public Rejected {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.FAILED;
            }
        }
    }

    /** The fraud screening of the reserved transfer. */
    sealed interface Screen extends SagaStep permits Screen.Opened, Screen.Cleared, Screen.FlaggedTooLate {

        @Override
        default SagaStepName step() {
            return SagaStepName.SCREEN;
        }

        record Opened(UUID transferId, Instant at, Instant deadline) implements Screen, Wait {

            public Opened {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
                Objects.requireNonNull(deadline, "deadline");
            }

            /** A screening that waits for the fraud verdict for {@code timeout} from the instant it opens. */
            public static Opened withTimeout(UUID transferId, Instant openedAt, Duration timeout) {
                Objects.requireNonNull(openedAt, "openedAt");
                Objects.requireNonNull(timeout, "timeout");
                return new Opened(transferId, openedAt, openedAt.plus(timeout));
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.RETRY;
            }
        }

        record Cleared(UUID transferId, Instant at, BigDecimal score, List<String> reasons) implements Screen, Verdict {

            public Cleared {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
                Objects.requireNonNull(score, "score");
                reasons = copyOfReasons(reasons);
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.OK;
            }

            @Override
            public FraudDecision decision() {
                return FraudDecision.CLEARED;
            }
        }

        /**
         * Flagged when the reservation would expire before the sender could confirm: the transfer
         * fails at once.
         */
        record FlaggedTooLate(UUID transferId, Instant at, BigDecimal score, List<String> reasons)
                implements Screen, Verdict {

            public FlaggedTooLate {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
                Objects.requireNonNull(score, "score");
                reasons = copyOfReasons(reasons);
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.FAILED;
            }

            @Override
            public FraudDecision decision() {
                return FraudDecision.FLAGGED;
            }
        }
    }

    /** The sender's confirmation of a transfer the screening flagged. */
    sealed interface Confirm extends SagaStep permits Confirm.Opened, Confirm.Confirmed {

        @Override
        default SagaStepName step() {
            return SagaStepName.CONFIRM;
        }

        record Opened(UUID transferId, Instant at, Instant deadline, BigDecimal score, List<String> reasons)
                implements Confirm, Wait, Verdict {

            public Opened {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
                Objects.requireNonNull(deadline, "deadline");
                Objects.requireNonNull(score, "score");
                reasons = copyOfReasons(reasons);
            }

            /** A deadline equal to {@code now} has not expired yet: the sender may still confirm at that instant. */
            public boolean isPastDeadline(Instant now) {
                return deadline.isBefore(now);
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.RETRY;
            }

            @Override
            public FraudDecision decision() {
                return FraudDecision.FLAGGED;
            }
        }

        record Confirmed(UUID transferId, Instant at) implements Confirm {

            public Confirmed {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.OK;
            }
        }
    }

    /** The settlement postings on the ledger. */
    sealed interface Post extends SagaStep permits Post.Posted, Post.Rejected {

        @Override
        default SagaStepName step() {
            return SagaStepName.POST;
        }

        record Posted(UUID transferId, Instant at) implements Post {

            public Posted {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.OK;
            }
        }

        record Rejected(UUID transferId, Instant at, Rejection rejection) implements Post, Refusal {

            public Rejected {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
                Objects.requireNonNull(rejection, "rejection");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.FAILED;
            }
        }
    }

    /** The release of the hold of a transfer that will not be posted. */
    sealed interface Release extends SagaStep permits Release.Pending, Release.Released, Release.Rejected {

        @Override
        default SagaStepName step() {
            return SagaStepName.RELEASE;
        }

        record Pending(UUID transferId, Instant at) implements Release {

            public Pending {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.RETRY;
            }
        }

        record Released(UUID transferId, Instant at) implements Release {

            public Released {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.COMPENSATED;
            }
        }

        record Rejected(UUID transferId, Instant at, Rejection rejection) implements Release, Refusal {

            public Rejected {
                Objects.requireNonNull(transferId, "transferId");
                Objects.requireNonNull(at, "at");
                Objects.requireNonNull(rejection, "rejection");
            }

            @Override
            public SagaStepOutcome outcome() {
                return SagaStepOutcome.FAILED;
            }
        }
    }
}
