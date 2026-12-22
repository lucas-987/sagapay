package dev.treyer.sagapay.fraud.application.port.out;

import dev.treyer.sagapay.fraud.domain.FraudAssessment;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The result of evaluating a transfer: one type per decision, none of which can be built without
 * what its contract requires.
 */
public sealed interface OutgoingFraudResultEvent {

    UUID transferId();

    UUID senderId();

    BigDecimal score();

    /** The rules that fired, in the order the scorer ran them. */
    List<FraudRule> reasons();

    String modelVersion();

    Instant occurredAt();

    /** {@code decidedAt}: when the assessment was made, the instant the result reports. */
    static OutgoingFraudResultEvent fromFraudAssessment(
            TransferWithReservedFunds transfer, FraudAssessment assessment, Instant decidedAt) {
        return switch (assessment.decision()) {
            case CLEARED ->
                new TransferCleared(
                        transfer.transferId(),
                        transfer.senderId(),
                        assessment.score(),
                        assessment.reasons(),
                        assessment.modelVersion(),
                        decidedAt);
            case FLAGGED ->
                new TransferFlagged(
                        transfer.transferId(),
                        transfer.senderId(),
                        assessment.score(),
                        assessment.reasons(),
                        assessment.modelVersion(),
                        decidedAt);
        };
    }

    record TransferCleared(
            UUID transferId,
            UUID senderId,
            BigDecimal score,
            List<FraudRule> reasons,
            String modelVersion,
            Instant occurredAt)
            implements OutgoingFraudResultEvent {
        public TransferCleared {
            Objects.requireNonNull(transferId, "transferId");
            Objects.requireNonNull(senderId, "senderId");
            Objects.requireNonNull(score, "score");
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
            Objects.requireNonNull(modelVersion, "modelVersion");
            Objects.requireNonNull(occurredAt, "occurredAt");
        }
    }

    record TransferFlagged(
            UUID transferId,
            UUID senderId,
            BigDecimal score,
            List<FraudRule> reasons,
            String modelVersion,
            Instant occurredAt)
            implements OutgoingFraudResultEvent {
        public TransferFlagged {
            Objects.requireNonNull(transferId, "transferId");
            Objects.requireNonNull(senderId, "senderId");
            Objects.requireNonNull(score, "score");
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
            Objects.requireNonNull(modelVersion, "modelVersion");
            Objects.requireNonNull(occurredAt, "occurredAt");
        }
    }
}
