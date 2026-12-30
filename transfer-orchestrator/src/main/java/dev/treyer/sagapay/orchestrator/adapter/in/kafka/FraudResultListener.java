package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.CloudEventHeaders;
import dev.treyer.sagapay.common.event.UnreadableEventException;
import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.orchestrator.application.port.in.ApplyScreeningResultUseCase;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Component
public class FraudResultListener {

    private static final String CLEARED_TYPE = CloudEventHeaders.getEventType(TransferCleared.getClassSchema());
    private static final String FLAGGED_TYPE = CloudEventHeaders.getEventType(TransferFlagged.getClassSchema());

    private final ApplyScreeningResultUseCase applyScreeningResult;
    private final AvroEventDecoder decoder;

    public FraudResultListener(
            ApplyScreeningResultUseCase applyScreeningResult,
            @Qualifier("fraudResultDecoder") AvroEventDecoder fraudResultDecoder) {
        this.applyScreeningResult = applyScreeningResult;
        this.decoder = fraudResultDecoder;
    }

    @KafkaListener(topics = "${kafka.topics.fraud-results}", groupId = "orchestrator-fraud")
    public void onFraudResult(ConsumerRecord<String, byte[]> record) {
        if (record.value() == null) {
            throw new MalformedFraudResultException("fraud result has no value");
        }
        String type = getHeaderValue(record, CloudEventHeaders.TYPE);
        // A result left unapplied would leave its transfer waiting with no trace of why: unlike the
        // consumers of the transfer events, what is unknown here is set aside, not ignored.
        if (!CLEARED_TYPE.equals(type) && !FLAGGED_TYPE.equals(type)) {
            throw new MalformedFraudResultException("fraud result has an unknown type or version");
        }
        UUID eventId = eventIdFromConsumerRecord(record);
        applyScreeningResult.applyScreeningResult(
                screeningResultFromSpecificRecord(eventId, specificRecordFromConsumerRecord(record, type)));
    }

    private SpecificRecord specificRecordFromConsumerRecord(ConsumerRecord<String, byte[]> record, String type) {
        SpecificRecord result;
        try {
            result = decoder.decode(record.value());
        } catch (UnreadableEventException e) {
            throw new MalformedFraudResultException("fraud result is not readable", e);
        }
        if (!CloudEventHeaders.getEventType(result.getSchema()).equals(type)) {
            throw new MalformedFraudResultException("fraud result does not hold the event its type names");
        }
        return result;
    }

    private static ScreeningResult screeningResultFromSpecificRecord(UUID eventId, SpecificRecord result) {
        return switch (result) {
            case TransferCleared cleared ->
                new ScreeningResult(
                        eventId,
                        cleared.getTransferId(),
                        ScreeningDecision.CLEARED,
                        requireScore(cleared.getScore()),
                        getRuleNames(cleared.getReasons()));
            case TransferFlagged flagged ->
                new ScreeningResult(
                        eventId,
                        flagged.getTransferId(),
                        ScreeningDecision.FLAGGED,
                        requireScore(flagged.getScore()),
                        getRuleNames(flagged.getReasons()));
            default ->
                throw new IllegalStateException(
                        "not a fraud result: " + result.getSchema().getFullName());
        };
    }

    private static List<String> getRuleNames(List<ScreeningRule> rules) {
        return rules.stream().map(Enum::name).toList();
    }

    // The schema types the score as any double; a comparison with NaN is false, hence the negation.
    private static BigDecimal requireScore(double score) {
        if (!(score >= 0 && score <= 1)) {
            throw new MalformedFraudResultException("fraud result has an invalid score");
        }
        return BigDecimal.valueOf(score);
    }

    private static UUID eventIdFromConsumerRecord(ConsumerRecord<String, byte[]> record) {
        String id = getHeaderValue(record, CloudEventHeaders.ID);
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new MalformedFraudResultException("fraud result has an invalid id", e);
        }
    }

    private static String getHeaderValue(ConsumerRecord<String, byte[]> record, String name) {
        return CloudEventHeaders.findHeaderValue(record.headers(), name)
                .orElseThrow(() -> new MalformedFraudResultException("fraud result has no " + name + " header"));
    }
}
