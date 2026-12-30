package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Records of {@code payments.fraud.results} in the form the fraud service publishes them. */
public final class FraudResultTestPayloads {

    private static final String TOPIC = "payments.fraud.results";
    private static final Instant DECIDED_AT = Instant.parse("2026-11-01T10:00:00Z");

    private FraudResultTestPayloads() {}

    public static byte[] encodedCleared(UUID transferId) {
        return EventPayloads.encode(new TransferCleared(
                transferId, UUID.randomUUID(), 0.15, List.of(ScreeningRule.AMOUNT_ROUND), "v1", DECIDED_AT));
    }

    public static ProducerRecord<String, byte[]> cleared(UUID eventId, UUID transferId) {
        return record(eventId.toString(), "TransferCleared.v1", transferId, encodedCleared(transferId));
    }

    public static ProducerRecord<String, byte[]> flagged(UUID eventId, UUID transferId) {
        byte[] value = EventPayloads.encode(new TransferFlagged(
                transferId, UUID.randomUUID(), 0.92, List.of(ScreeningRule.AMOUNT_ROUND), "v1", DECIDED_AT));
        return record(eventId.toString(), "TransferFlagged.v1", transferId, value);
    }

    /** A record under the headers the orchestrator reads; a null argument leaves its header out. */
    public static ProducerRecord<String, byte[]> record(String eventId, String type, UUID transferId, byte[] value) {
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(TOPIC, transferId.toString(), value);
        if (eventId != null) {
            record.headers().add("ce_id", eventId.getBytes(StandardCharsets.UTF_8));
        }
        if (type != null) {
            record.headers().add("ce_type", type.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }
}
