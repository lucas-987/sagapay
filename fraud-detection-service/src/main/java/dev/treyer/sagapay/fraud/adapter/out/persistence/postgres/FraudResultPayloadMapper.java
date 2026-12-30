package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import org.apache.avro.specific.SpecificRecord;

/** The data of an event of {@code payments.fraud.results}: the record its Avro schema generates. */
final class FraudResultPayloadMapper {

    private FraudResultPayloadMapper() {}

    static SpecificRecord payloadFromOutgoingFraudResultEvent(OutgoingFraudResultEvent event) {
        return switch (event) {
            case OutgoingFraudResultEvent.TransferCleared cleared ->
                new TransferCleared(
                        cleared.transferId(),
                        cleared.senderId(),
                        cleared.score().doubleValue(),
                        cleared.reasons().stream()
                                .map(FraudResultPayloadMapper::screeningRuleFromFraudRule)
                                .toList(),
                        cleared.modelVersion(),
                        cleared.occurredAt());
            case OutgoingFraudResultEvent.TransferFlagged flagged ->
                new TransferFlagged(
                        flagged.transferId(),
                        flagged.senderId(),
                        flagged.score().doubleValue(),
                        flagged.reasons().stream()
                                .map(FraudResultPayloadMapper::screeningRuleFromFraudRule)
                                .toList(),
                        flagged.modelVersion(),
                        flagged.occurredAt());
        };
    }

    /** Written as the names of the rules that fired, in the order the scorer ran them. */
    private static ScreeningRule screeningRuleFromFraudRule(FraudRule rule) {
        return ScreeningRule.valueOf(rule.name());
    }
}
