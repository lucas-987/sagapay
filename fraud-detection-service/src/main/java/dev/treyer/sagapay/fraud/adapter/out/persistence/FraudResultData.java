package dev.treyer.sagapay.fraud.adapter.out.persistence;

import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.domain.FraudDecision;
import dev.treyer.sagapay.fraud.domain.FraudResultEventType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The {@code data} of an event of {@code payments.fraud.results}: its schema in
 * {@code events.asyncapi.yaml}.
 */
record FraudResultData(
        UUID transferId,
        UUID senderId,
        String decision,
        BigDecimal score,
        List<String> reasons,
        String modelVersion,
        Instant ts) {

    static FraudResultData fromOutgoingFraudResultEvent(OutgoingFraudResultEvent event) {
        FraudDecision decision = switch (event) {
            case OutgoingFraudResultEvent.TransferCleared ignored -> FraudDecision.CLEARED;
            case OutgoingFraudResultEvent.TransferFlagged ignored -> FraudDecision.FLAGGED;
        };
        return new FraudResultData(
                event.transferId(),
                event.senderId(),
                decision.name(),
                event.score(),
                event.reasons().stream().map(Enum::name).toList(),
                event.modelVersion(),
                event.occurredAt());
    }

    static FraudResultEventType getFraudResultEventType(OutgoingFraudResultEvent event) {
        return switch (event) {
            case OutgoingFraudResultEvent.TransferCleared ignored -> FraudResultEventType.TRANSFER_CLEARED;
            case OutgoingFraudResultEvent.TransferFlagged ignored -> FraudResultEventType.TRANSFER_FLAGGED;
        };
    }
}
