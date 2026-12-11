package dev.treyer.sagapay.fraud.adapter.out.persistence;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import dev.treyer.sagapay.fraud.adapter.out.FraudResultEventType;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.domain.FraudDecision;
import dev.treyer.sagapay.fraud.domain.FraudRule;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The {@code data} of an event of {@code payments.fraud.results}, one record per event with the
 * schema of the same name in {@code events.asyncapi.yaml}. Both events carry the same fields and
 * keep a record each, since each says something else.
 */
@JsonPropertyOrder({"transferId", "senderId", "decision", "score", "reasons", "modelVersion", "ts"})
sealed interface FraudResultPayload {

    UUID transferId();

    UUID senderId();

    BigDecimal score();

    List<String> reasons();

    String modelVersion();

    Instant ts();

    /** The decision, fixed by each record so that no payload can carry the other one. */
    @JsonProperty("decision")
    String decision();

    /** The event the payload belongs to, stored beside it rather than in it. */
    @JsonIgnore
    FraudResultEventType eventType();

    record TransferClearedPayload(
            UUID transferId, UUID senderId, BigDecimal score, List<String> reasons, String modelVersion, Instant ts)
            implements FraudResultPayload {

        static TransferClearedPayload fromTransferCleared(OutgoingFraudResultEvent.TransferCleared event) {
            return new TransferClearedPayload(
                    event.transferId(),
                    event.senderId(),
                    event.score(),
                    reasonsOf(event.reasons()),
                    event.modelVersion(),
                    event.occurredAt());
        }

        @Override
        public String decision() {
            return FraudDecision.CLEARED.name();
        }

        @Override
        public FraudResultEventType eventType() {
            return FraudResultEventType.TRANSFER_CLEARED;
        }
    }

    record TransferFlaggedPayload(
            UUID transferId, UUID senderId, BigDecimal score, List<String> reasons, String modelVersion, Instant ts)
            implements FraudResultPayload {

        static TransferFlaggedPayload fromTransferFlagged(OutgoingFraudResultEvent.TransferFlagged event) {
            return new TransferFlaggedPayload(
                    event.transferId(),
                    event.senderId(),
                    event.score(),
                    reasonsOf(event.reasons()),
                    event.modelVersion(),
                    event.occurredAt());
        }

        @Override
        public String decision() {
            return FraudDecision.FLAGGED.name();
        }

        @Override
        public FraudResultEventType eventType() {
            return FraudResultEventType.TRANSFER_FLAGGED;
        }
    }

    static FraudResultPayload fromOutgoingFraudResultEvent(OutgoingFraudResultEvent event) {
        return switch (event) {
            case OutgoingFraudResultEvent.TransferCleared cleared ->
                TransferClearedPayload.fromTransferCleared(cleared);
            case OutgoingFraudResultEvent.TransferFlagged flagged ->
                TransferFlaggedPayload.fromTransferFlagged(flagged);
        };
    }

    /** Written as the names of the rules that fired, in the order the scorer ran them. */
    private static List<String> reasonsOf(List<FraudRule> reasons) {
        return reasons.stream().map(Enum::name).toList();
    }
}
